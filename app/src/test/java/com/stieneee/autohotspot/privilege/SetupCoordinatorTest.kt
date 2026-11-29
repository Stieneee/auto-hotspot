package com.stieneee.autohotspot.privilege

import com.stieneee.autohotspot.core.PrivilegeState
import com.stieneee.autohotspot.core.Refusal
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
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
        return SetupCoordinator(switches, probe, adb, localAdb, store, { logs += it }, { NOW })
    }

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
        val c = SetupCoordinator(switches, probe, adb, failing, store, { logs += it }, { NOW })
        switches.clock = { testScheduler.currentTime }
        assertTrue(c.ensureReady(false) is SetupOutcome.Failed)
        assertEquals(1, adb.dropTcpModeCalls)
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun cancellationAfterTcpRequestRollsBack() = runTest {
        val hang = object : LocalAdb by localAdb {
            override suspend fun awaitPort(open: Boolean, budgetMs: Long): Boolean = awaitCancellation()
        }
        val c = SetupCoordinator(switches, probe, adb, hang, store, { logs += it }, { NOW })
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
            override suspend fun enableListener(): Boolean = error("boom")
        }
        val c = SetupCoordinator(switches, probe, boom, localAdb, store, { logs += it }, { NOW })
        assertTrue(c.ensureReady(false) is SetupOutcome.Failed)
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun cancellationStillRestoresWireless() = runTest {
        val hang = object : SetupAdb by adb {
            override suspend fun connectTls(timeoutMs: Long): TlsResult = awaitCancellation()
        }
        val c = SetupCoordinator(switches, probe, hang, localAdb, store, { logs += it }, { NOW })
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
