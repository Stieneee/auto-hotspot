package com.stieneee.autohotspot.privilege

import com.stieneee.autohotspot.core.PrivilegeState
import com.stieneee.autohotspot.core.Refusal
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private const val NOW = 5_000L

@OptIn(ExperimentalCoroutinesApi::class)
class SetupCoordinatorTest {
    private val switches = FakeSwitches().apply { boot = 4 }
    private val probe = FakeProbe()
    private val adb = FakeSetupAdb()
    private val localAdb = FakeAdb()
    private val store = FakeStore(PrivilegeState(knownNetworks = setOf("home")))
    private val logs = mutableListOf<String>()

    private fun TestScope.coordinator(): SetupCoordinator {
        switches.clock = { testScheduler.currentTime }
        adb.log = switches.log
        return build(adb, localAdb)
    }

    private fun TestScope.build(setupAdb: SetupAdb, local: LocalAdb) =
        SetupCoordinator(switches, probe, setupAdb, local, store, { logs += it }, { NOW }, backgroundScope)

    @Test fun unattendedKnownNetworkPrimesAndRestoresWirelessOff() = runTest {
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(ownerPresent = false))
        assertEquals(listOf(true, false), switches.wirelessWrites)
        assertEquals(4, store.state.primedBootCount)
        assertEquals(NOW, store.state.lastSessionAtMs)
        assertEquals(1, adb.disconnectCalls)
    }

    @Test fun unknownNetworkUnattendedTouchesNothing() = runTest {
        probe.fp = "cafe"
        assertEquals(SetupOutcome.WaitingForKnownWifi, coordinator().ensureReady(false))
        assertTrue(switches.wirelessWrites.isEmpty()); assertEquals(0, adb.tlsCalls)
    }

    @Test fun ownerPresentLearnsANewNetwork() = runTest {
        probe.fp = "cafe"
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(true))
        assertTrue("cafe" in store.state.knownNetworks)
    }

    @Test fun bounceWithNoAnswerRecordsRefusal() = runTest {
        switches.wirelessHolds = false
        assertEquals(SetupOutcome.Refused, coordinator().ensureReady(false))
        assertEquals(Refusal("home", 1, NOW), store.state.refusal)
        assertEquals(0, adb.tlsCalls)
        assertEquals(false, switches.wirelessWrites.last())
    }

    @Test fun bounceThenOwnerAllowsWithinAMinuteCarriesOn() = runTest {
        switches.wirelessHolds = false; switches.wirelessComesOnAfterMs = 20_000
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
        assertNull(store.state.refusal)
        assertEquals(false, switches.wirelessWrites.last())
    }

    @Test fun lateApprovalFinishesAndSwitchesWirelessOff() = runTest {
        switches.wireless = true; store.state = store.state.copy(refusal = Refusal("home", 1, 0))
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
        assertEquals(listOf(false), switches.wirelessWrites)
    }

    @Test fun wirelessFoundOnByOwnerIsLeftOn() = runTest {
        switches.wireless = true
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
        assertTrue(switches.wirelessWrites.isEmpty())
    }

    @Test fun afterPairingGrantsPermissionAndSwitchesWirelessOff() = runTest {
        switches.permission = false; switches.wireless = true; adb.grantSetsPermissionOn = switches
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(ownerPresent = true, afterPairing = true))
        assertEquals(1, adb.grantCalls)
        assertEquals(listOf(false), switches.wirelessWrites)
    }

    @Test fun lostPairingReportsNeedsPairingAndRestoresWireless() = runTest {
        adb.tls = TlsResult.PairingRequired
        assertEquals(SetupOutcome.NeedsPairing, coordinator().ensureReady(false))
        assertEquals(listOf(true, false), switches.wirelessWrites)
        assertNull(store.state.primedBootCount)
    }

    @Test fun listenerNotOpeningFailsAndRestoresWireless() = runTest {
        localAdb.opensAfterEnable = false
        assertTrue(coordinator().ensureReady(false) is SetupOutcome.Failed)
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun ownerPresentClearsBackoff() = runTest {
        store.state = store.state.copy(refusal = Refusal("home", 3, NOW))
        switches.wirelessHolds = false
        assertEquals(SetupOutcome.Refused, coordinator().ensureReady(true))
        assertEquals(listOf(true, false), switches.wirelessWrites)
        assertEquals(Refusal("home", 1, NOW), store.state.refusal)
    }

    @Test fun lateApprovalWithOwnerPresentStillSwitchesWirelessOff() = runTest {
        switches.wireless = true; store.state = store.state.copy(refusal = Refusal("home", 1, 0))
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(ownerPresent = true))
        assertEquals(listOf(false), switches.wirelessWrites)
    }

    @Test fun failureLogCarriesNoAddress() = runTest {
        adb.tls = TlsResult.Unreachable("failed to connect to /10.0.0.2 (port 37000)")
        assertTrue(coordinator().ensureReady(false) is SetupOutcome.Failed)
        assertTrue(logs.none { "10.0.0.2" in it || "37000" in it })
        assertTrue(logs.all { '\n' !in it })
    }

    @Test fun exposedListenerFailsClosedAndRollsBackBeforeWirelessOff() = runTest {
        adb.reachableOffLoopback = true
        assertTrue(coordinator().ensureReady(false) is SetupOutcome.Failed)
        assertNull(store.state.primedBootCount)
        assertEquals(1, adb.dropTcpModeCalls)
        assertTrue(switches.log.indexOf("dropTcpMode") < switches.log.indexOf("wireless:false"))
        assertTrue(switches.log.indexOf("dropTcpMode") < switches.log.indexOf("disconnect"))
    }

    @Test fun loopbackPortNeverOpeningRollsBack() = runTest {
        localAdb.opensAfterEnable = false
        assertTrue(coordinator().ensureReady(false) is SetupOutcome.Failed)
        assertEquals(1, adb.dropTcpModeCalls)
    }

    @Test fun listenerNotAppliedDoesNotRollBack() = runTest {
        adb.listenerWorks = false
        assertTrue(coordinator().ensureReady(false) is SetupOutcome.Failed)
        assertEquals(0, adb.dropTcpModeCalls)
    }

    @Test fun exceptionAfterTcpRequestRollsBack() = runTest {
        val failing = object : LocalAdb by localAdb {
            override suspend fun awaitPort(open: Boolean, budgetMs: Long): Boolean = error("boom")
        }
        val c = build(adb, failing)
        switches.clock = { testScheduler.currentTime }
        assertTrue(c.ensureReady(false) is SetupOutcome.Failed)
        assertEquals(1, adb.dropTcpModeCalls)
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun cancellationAfterTcpRequestRollsBack() = runTest {
        val hang = object : LocalAdb by localAdb {
            override suspend fun awaitPort(open: Boolean, budgetMs: Long): Boolean = awaitCancellation()
        }
        val c = build(adb, hang)
        val job = launch { c.ensureReady(false) }
        advanceTimeBy(2_000)
        runCurrent()
        job.cancelAndJoin()
        assertEquals(1, adb.dropTcpModeCalls)
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun successDoesNotRollBack() = runTest {
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
        assertEquals(0, adb.dropTcpModeCalls)
    }

    @Test fun rollbackFailureDoesNotSkipWirelessOff() = runTest {
        adb.reachableOffLoopback = true; adb.dropTcpModeThrows = true
        assertTrue(coordinator().ensureReady(false) is SetupOutcome.Failed)
        assertEquals(listOf(true, false), switches.wirelessWrites)
        assertEquals(1, adb.disconnectCalls)
    }

    @Test fun stillExposedAfterRollbackIsLogged() = runTest {
        adb.reachableOffLoopback = true
        coordinator().ensureReady(false)
        assertTrue("Set-up failed: debugging port could not be closed" in logs)
    }

    @Test fun stalledAdbCallTimesOutAndStillRestoresWireless() = runTest {
        adb.onConnectTls = { awaitCancellation() }
        assertEquals(SetupOutcome.Failed("timed out"), coordinator().ensureReady(false))
        assertEquals(listOf(true, false), switches.wirelessWrites)
        assertNull(store.state.primedBootCount)
        assertTrue("Set-up failed: timed out" in logs)
    }

    @Test fun stalledRollbackDoesNotBlockWirelessOff() = runTest {
        localAdb.opensAfterEnable = false
        adb.onDropTcpMode = { awaitCancellation() }
        assertTrue(coordinator().ensureReady(false) is SetupOutcome.Failed)
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun stalledDisconnectDoesNotBlockWirelessOff() = runTest {
        adb.onDisconnect = { awaitCancellation() }
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun lateSuccessAfterDeadlineDoesNotPrime() = runTest {
        adb.onConnectTls = { withContext(NonCancellable) { delay(130_000) } }
        assertEquals(SetupOutcome.Failed("timed out"), coordinator().ensureReady(false))
        advanceTimeBy(200_000)
        runCurrent()
        assertNull(store.state.primedBootCount)
    }

    @Test fun cancellationWhileSendingTcpRequestRollsBack() = runTest {
        adb.onEnableListenerSent = { awaitCancellation() }
        val c = coordinator()
        val job = launch { c.ensureReady(false) }
        advanceTimeBy(2_000)
        runCurrent()
        job.cancelAndJoin()
        assertEquals(1, adb.dropTcpModeCalls)
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun wirelessOnWriteCannotLandAfterTheOffWrite() = runBlocking {
        // Real threads: a settings write is a blocking call that cancellation cannot interrupt.
        val work = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val inWrite = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        switches.beforeWirelessWrite = { on ->
            if (on) {
                inWrite.complete(Unit)
                release.await(10, TimeUnit.SECONDS)
            }
        }
        val c = SetupCoordinator(switches, probe, adb, localAdb, store, { logs += it }, { NOW }, work)
        val caller = launch(Dispatchers.Default) { c.ensureReady(false) }
        inWrite.await()
        caller.cancel()
        // Give clean-up every chance to run while the "on" write is still in progress.
        withTimeoutOrNull(1_000) { caller.join() }
        release.countDown()
        caller.join()
        work.coroutineContext[Job]!!.children.toList().forEach { it.join() }
        work.cancel()
        assertEquals(false, switches.wirelessWrites.last())
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun cancellationDuringDialogWaitRestoresWireless() = runTest {
        switches.wirelessHolds = false
        val c = coordinator()
        val job = launch { c.ensureReady(false) }
        advanceTimeBy(10_000)
        runCurrent()
        job.cancelAndJoin()
        assertEquals(listOf(true, false), switches.wirelessWrites)
        assertEquals(0, adb.tlsCalls)
    }

    @Test fun refusalIsDecidedBeforeAnyAdbWork() = runTest {
        switches.wirelessHolds = false
        adb.onConnectTls = { error("adb work must not start") }
        assertEquals(SetupOutcome.Refused, coordinator().ensureReady(false))
        assertEquals(0, adb.tlsCalls)
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun dialogWaitDoesNotCountAgainstTheSetupDeadline() = runTest {
        // Owner answers after 50 s; adb work then takes 100 s: inside its own 120 s deadline.
        switches.wirelessHolds = false; switches.wirelessComesOnAfterMs = 50_000
        adb.onConnectTls = { delay(100_000) }
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
    }

    @Test fun abandonedJobCannotRequestTcpModeLater() = runTest {
        val release = CompletableDeferred<Unit>()
        adb.onBeforeRequest = { release.await() }
        assertEquals(SetupOutcome.Failed("timed out"), coordinator().ensureReady(false))
        release.complete(Unit)
        runCurrent()
        assertEquals(listOf(false), adb.mayRequestAnswers)
        assertEquals(0, adb.requestsSent)
        assertEquals(0, adb.dropTcpModeCalls)
    }

    @Test fun requestWonBeforeAbandonIsRolledBack() = runTest {
        adb.onEnableListenerSent = { withContext(NonCancellable) { delay(200_000) } }
        assertEquals(SetupOutcome.Failed("timed out"), coordinator().ensureReady(false))
        assertEquals(listOf(true), adb.mayRequestAnswers)
        assertEquals(1, adb.dropTcpModeCalls)
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun stalledRollbackAfterExposureIsLogged() = runTest {
        adb.reachableOffLoopback = true
        adb.onDropTcpMode = { awaitCancellation() }
        assertTrue(coordinator().ensureReady(false) is SetupOutcome.Failed)
        assertTrue("Set-up failed: debugging port could not be closed" in logs)
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun listenerLoopbackOnlySucceeds() = runTest {
        adb.reachableOffLoopback = false
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
        assertEquals(0, adb.dropTcpModeCalls)
    }

    @Test fun alreadyPrimedDoesNothing() = runTest {
        store.state = store.state.copy(primedBootCount = 4)
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
        assertTrue(switches.wirelessWrites.isEmpty()); assertEquals(0, adb.tlsCalls)
    }

    @Test fun backingOffWaitsAndTouchesNothing() = runTest {
        store.state = store.state.copy(refusal = Refusal("home", 3, NOW))
        assertEquals(SetupOutcome.WaitingForKnownWifi, coordinator().ensureReady(false))
        assertTrue(switches.wirelessWrites.isEmpty())
    }

    @Test fun tlsUnreachableFailsAndRestoresWireless() = runTest {
        adb.tls = TlsResult.Unreachable("no endpoint")
        assertTrue(coordinator().ensureReady(false) is SetupOutcome.Failed)
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun grantNotHeldFailsAndRestoresWireless() = runTest {
        switches.permission = false; switches.wireless = true
        // decide() says NeedsPairing without permission unless wireless is already on, so use afterPairing
        adb.grantWorks = false
        assertEquals(
            SetupOutcome.Failed("permission not granted"),
            coordinator().ensureReady(ownerPresent = true, afterPairing = true),
        )
        assertEquals(listOf(false), switches.wirelessWrites)
    }

    @Test fun throwingStepStillRestoresWireless() = runTest {
        val boom = object : SetupAdb by adb {
            override suspend fun enableListener(mayRequest: () -> Boolean): Boolean = error("boom")
        }
        val c = build(boom, localAdb)
        assertTrue(c.ensureReady(false) is SetupOutcome.Failed)
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun cancellationStillRestoresWireless() = runTest {
        val hang = object : SetupAdb by adb {
            override suspend fun connectTls(timeoutMs: Long): TlsResult = awaitCancellation()
        }
        val c = build(hang, localAdb)
        val job = launch { c.ensureReady(false) }
        runCurrent()
        job.cancelAndJoin()
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun logLinesCarryNoNetworkDetails() = runTest {
        coordinator().ensureReady(false)
        assertTrue(logs.isNotEmpty())
        assertTrue(logs.none { "home" in it })
    }
}
