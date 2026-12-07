package com.stieneee.autohotspot.privilege

import com.stieneee.autohotspot.core.PrivilegeState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOW = 1_000L

@OptIn(ExperimentalCoroutinesApi::class)
class PrivilegedSessionTest {
    private val primed = PrivilegeState(primedBootCount = 1)
    private val switches = FakeSwitches()
    private val adb = FakeAdb()
    private val store = FakeStore(primed)
    private val guard = FakeGuard()

    private fun TestScope.session() =
        PrivilegedSession(switches, adb, store, FakeHotspot(), backgroundScope, guard) { NOW }

    @Test fun unauthorisedKeyRecordsPairingLost() = runTest {
        adb.launch = LaunchResult.Unauthorised
        assertEquals(SessionResult.NeedsPairing, session().run { 1 })
        assertTrue(store.state.pairingLost)
    }

    @Test fun successfulSessionClearsPairingLost() = runTest {
        store.state = primed.copy(pairingLost = true)
        assertEquals(SessionResult.Done(1), session().run { 1 })
        assertFalse(store.state.pairingLost)
    }

    @Test fun guardIsArmedBeforeTheOnWriteAndDisarmedAfterCleanUp() = runTest {
        var armedAtOnWrite = false
        switches.onUsbWrite = { on -> if (on) armedAtOnWrite = guard.armed }
        session().run { 1 }
        assertTrue(armedAtOnWrite)
        assertEquals(listOf("arm", "disarm"), guard.calls)
        assertFalse(guard.armed)
    }

    @Test fun guardIsNotArmedWhenDebuggingWasAlreadyOn() = runTest {
        adb.open = true
        session().run { 1 }
        assertTrue(guard.calls.isEmpty())
    }

    @Test fun guardStaysArmedWhenTheOffWriteFails() = runTest {
        switches.offWriteResult = false
        session().run { 1 }
        assertTrue(guard.armed)
        assertEquals(listOf("arm"), guard.calls)
    }

    @Test fun guardFailureNeverFailsASession() = runTest {
        guard.throws = true
        assertEquals(SessionResult.Done(1), session().run { 1 })
        assertEquals(listOf(true, false), switches.usbWrites)
        assertFalse(store.state.sessionInProgress)
    }

    @Test fun firstPortMissStaysPrimed() = runTest {
        adb.opensAfterEnable = false
        assertEquals(SessionResult.Failed(PrivilegedSession.PORT_DID_NOT_OPEN), session().run { 1 })
        assertEquals(1, store.state.primedBootCount)
        assertEquals(listOf(true, false), switches.usbWrites)
    }

    @Test fun portThatOpensResetsTheMissCount() = runTest {
        adb.opensAfterEnable = false
        session().run { 1 }
        adb.opensAfterEnable = true
        session().run { 1 }
        adb.opensAfterEnable = false
        session().run { 1 }
        assertEquals("one miss after a good session must not un-prime", 1, store.state.primedBootCount)
    }

    @Test fun blockNeverStartsAfterTheDeadline() = runTest {
        adb.onLaunch = { withContext(NonCancellable) { delay(PrivilegedSession.SESSION_DEADLINE_MS + 1_000) } }
        var ran = false
        assertEquals(SessionResult.Failed(PrivilegedSession.TIMED_OUT), session().run { ran = true })
        advanceTimeBy(5_000)
        runCurrent()
        assertFalse(ran)
    }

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

    @Test fun portNeverOpeningTwiceInARowUnprimesAndSwitchesOff() = runTest {
        adb.opensAfterEnable = false
        session().run { 1 }
        switches.usbWrites.clear()
        assertEquals(SessionResult.NotPrimed, session().run { 1 })
        assertNull(store.state.primedBootCount)
        assertEquals(listOf(true, false), switches.usbWrites)
        assertFalse(store.state.sessionInProgress)
    }

    @Test fun blockedWithOwnersDebuggingOnWritesNothing() = runTest {
        // The owner's adbd is listening, but a blocked app reads the port as closed.
        adb.open = false
        adb.blocked = true
        assertEquals(SessionResult.Failed("blocked by battery optimisation"), session().run { 1 })
        assertTrue(switches.usbWrites.isEmpty())
        assertTrue(store.history.isEmpty())
        assertFalse(guard.armed)
        assertTrue(guard.calls.isEmpty())
    }

    @Test fun blockedButStaleRecordStillSwitchesOff() = runTest {
        store.state = primed.copy(sessionInProgress = true)
        adb.open = false
        adb.blocked = true
        adb.opensAfterEnable = false
        assertEquals(SessionResult.Failed(PrivilegedSession.BLOCKED), session().run { 1 })
        assertEquals(false, switches.usbWrites.last())
        assertFalse(store.state.sessionInProgress)
        assertEquals(1, store.state.primedBootCount)
    }

    @Test fun closedPortNotBlockedStillOwnsAndSwitchesOnAndOff() = runTest {
        adb.open = false
        adb.blocked = false
        assertEquals(SessionResult.Done(1), session().run { 1 })
        assertEquals(listOf(true, false), switches.usbWrites)
        assertFalse(store.state.sessionInProgress)
    }

    @Test fun blockedPortIsReportedAsBlockedAndNeverUnprimes() = runTest {
        // One earlier miss: a second ordinary miss would un-prime.
        store.state = primed.copy(portMisses = 1)
        adb.blocked = true
        adb.opensAfterEnable = false
        repeat(2) {
            assertEquals(SessionResult.Failed(PrivilegedSession.BLOCKED), session().run { 1 })
        }
        assertEquals("blocked by battery optimisation", PrivilegedSession.BLOCKED)
        assertEquals(1, store.state.primedBootCount)
        assertEquals(1, store.state.portMisses)
        assertTrue(switches.usbWrites.isEmpty())
        assertTrue(store.history.isEmpty())
    }

    @Test fun portMissThatTurnsOutBlockedCountsNoMissAndStillSwitchesOff() = runTest {
        // Not blocked at the start, so the closed port is ours; the block begins mid-session.
        store.state = primed.copy(portMisses = 1)
        adb.opensAfterEnable = false
        adb.onAwaitOpen = { adb.blocked = true }
        assertEquals(SessionResult.Failed(PrivilegedSession.BLOCKED), session().run { 1 })
        assertEquals(1, store.state.primedBootCount)
        assertEquals(1, store.state.portMisses)
        assertEquals(listOf(true, false), switches.usbWrites)
        assertFalse(store.state.sessionInProgress)
    }

    @Test fun portMissStillUnprimesOnTheSecondMissWhenExempt() = runTest {
        switches.background = true
        adb.opensAfterEnable = false
        assertEquals(SessionResult.Failed(PrivilegedSession.PORT_DID_NOT_OPEN), session().run { 1 })
        assertEquals(1, store.state.portMisses)
        assertEquals(SessionResult.NotPrimed, session().run { 1 })
        assertNull(store.state.primedBootCount)
        assertEquals(listOf(true, false, true, false), switches.usbWrites)
    }

    @Test fun portMissWhileNotExemptButNotBlockedStillCountsAndUnprimes() = runTest {
        switches.background = false
        adb.blocked = false
        adb.opensAfterEnable = false
        assertEquals(SessionResult.Failed(PrivilegedSession.PORT_DID_NOT_OPEN), session().run { 1 })
        assertEquals(1, store.state.portMisses)
        assertEquals(SessionResult.NotPrimed, session().run { 1 })
        assertNull(store.state.primedBootCount)
    }

    @Test fun launchThatCannotConnectBecauseOfABlockIsReportedAsBlocked() = runTest {
        store.state = primed.copy(portMisses = 1)
        adb.launch = LaunchResult.Failed("failed to connect to /127.0.0.1 (port 5555)")
        adb.onLaunch = { adb.blocked = true }
        assertEquals(SessionResult.Failed(PrivilegedSession.BLOCKED), session().run { 1 })
        assertEquals(1, store.state.primedBootCount)
        assertEquals(1, store.state.portMisses)
        assertEquals(listOf(true, false), switches.usbWrites)
    }

    @Test fun launchThatCannotConnectWhileNotExemptButNotBlockedIsUnreachable() = runTest {
        switches.background = false
        adb.blocked = false
        adb.launch = LaunchResult.Failed("failed to connect to /127.0.0.1 (port 5555)")
        assertEquals(SessionResult.Failed(PrivilegedSession.ADB_UNREACHABLE), session().run { 1 })
    }

    @Test fun unauthorisedKeyNeedsPairingStaysPrimedAndSwitchesOff() = runTest {
        adb.launch = LaunchResult.Unauthorised
        assertEquals(SessionResult.NeedsPairing, session().run { 1 })
        assertEquals(1, store.state.primedBootCount)
        assertEquals(listOf(true, false), switches.usbWrites)
    }

    @Test fun launchFailureCarriesAFixedReasonNotTheLibraryMessage() = runTest {
        adb.launch = LaunchResult.Failed("failed to connect to /127.0.0.1 (port 5555)")
        assertEquals(SessionResult.Failed(PrivilegedSession.ADB_UNREACHABLE), session().run { 1 })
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

    @Test fun recoveryWaitsForPortToCloseSoTheNextSessionOwnsTheSwitch() = runTest {
        store.state = primed.copy(sessionInProgress = true)
        adb.open = true
        assertTrue(session().recoverIfInterrupted())
        assertEquals(listOf(false to PrivilegedSession.PORT_DOWN_BUDGET_MS), adb.awaitClosedCalls)
        session().run { }
        assertEquals(listOf(false, true, false), switches.usbWrites)
    }

    @Test fun recoveryCancelledWhileWaitingForThePortRethrowsAndKeepsARetryableRecord() = runTest {
        store.state = primed.copy(sessionInProgress = true)
        adb.open = true
        val hang = object : LocalAdb by adb {
            override suspend fun awaitPort(open: Boolean, budgetMs: Long): Boolean = awaitCancellation()
        }
        val stuck = PrivilegedSession(switches, hang, store, FakeHotspot(), backgroundScope, guard) { NOW }
        var thrown: Throwable? = null
        val job = launch {
            try { stuck.recoverIfInterrupted() } catch (t: Throwable) { thrown = t; throw t }
        }
        runCurrent()
        job.cancelAndJoin()
        assertTrue(thrown is kotlinx.coroutines.CancellationException)
        assertTrue("record kept for a retry", store.state.sessionInProgress)
        assertTrue(session().recoverIfInterrupted())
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

    private fun assertSwitchedOffAndRecordCleared() {
        assertEquals(listOf(true, false), switches.usbWrites)
        assertFalse(store.state.sessionInProgress)
    }

    @Test fun stalledHelperLaunchTimesOutAndSwitchesOff() = runTest {
        adb.onLaunch = { awaitCancellation() }
        val r = session().run { 1 }
        assertTrue(r is SessionResult.Failed)
        assertEquals(PrivilegedSession.SESSION_DEADLINE_MS, testScheduler.currentTime)
        assertSwitchedOffAndRecordCleared()
        assertNull(store.state.lastSessionAtMs)
    }

    @Test fun stalledBlockTimesOutAndSwitchesOffAndStopsHelper() = runTest {
        val r = session().run<Int> { awaitCancellation() }
        assertTrue(r is SessionResult.Failed)
        assertSwitchedOffAndRecordCleared()
        assertEquals(1, stops())
    }

    @Test fun stalledStopHelperDoesNotBlockSwitchOff() = runTest {
        adb.onStopHelper = { awaitCancellation() }
        session().run { 1 }
        assertSwitchedOffAndRecordCleared()
    }

    @Test fun stalledDisconnectDoesNotBlockSwitchOff() = runTest {
        adb.onDisconnect = { awaitCancellation() }
        session().run { 1 }
        assertSwitchedOffAndRecordCleared()
    }

    @Test fun lateBlockResultAfterDeadlineIsNotRecorded() = runTest {
        val r = session().run { delay(40_000); 1 }
        assertEquals(SessionResult.Failed("timed out"), r)
        advanceTimeBy(20_000)
        assertNull(store.state.lastSessionAtMs)
    }

    @Test fun busyLockFailsAfterEightSecondsWithoutWrites() = runTest {
        PrivilegeLock.mutex.lock()
        try {
            assertEquals(SessionResult.Failed(PrivilegedSession.BUSY), session().run { 1 })
            assertEquals(PrivilegedSession.LOCK_WAIT_MS, testScheduler.currentTime)
            assertEquals(8_000L, PrivilegedSession.LOCK_WAIT_MS)
            assertTrue(switches.usbWrites.isEmpty())
            assertTrue(store.history.isEmpty())
        } finally {
            PrivilegeLock.mutex.unlock()
        }
    }

    @Test fun lockFreedWithinTheWaitProceeds() = runTest {
        PrivilegeLock.mutex.lock()
        val s = session()
        val result = async { s.run { 7 } }
        try {
            advanceTimeBy(5_000)
            runCurrent()
            assertFalse(result.isCompleted)
        } finally {
            PrivilegeLock.mutex.unlock()
        }
        assertEquals(SessionResult.Done(7), result.await())
        assertEquals(listOf(true, false), switches.usbWrites)
    }

    @Test fun lockIsReleasedAfterATimeout() = runTest {
        adb.onLaunch = { awaitCancellation() }
        session().run { 1 }
        adb.onLaunch = {}
        assertEquals(SessionResult.Done(2), session().run { 2 })
    }
}
