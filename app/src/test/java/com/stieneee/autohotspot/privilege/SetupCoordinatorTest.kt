package com.stieneee.autohotspot.privilege

import com.stieneee.autohotspot.core.PrivilegeState
import com.stieneee.autohotspot.core.Refusal
import com.stieneee.autohotspot.core.owingWirelessOffAfterPairing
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
import org.junit.Assert.assertFalse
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
    private val guard = FakeGuard()
    private var cannotSwitchOff = 0
    private var debtCleared = 0

    private fun TestScope.coordinator(): SetupCoordinator {
        switches.clock = { testScheduler.currentTime }
        adb.log = switches.log
        return build(adb, localAdb)
    }

    private fun TestScope.build(setupAdb: SetupAdb, local: LocalAdb) =
        SetupCoordinator(
            switches, probe, setupAdb, local, store, { logs += it }, { NOW }, backgroundScope,
            onCannotSwitchOff = { cannotSwitchOff++ }, guard = guard, onDebtCleared = { debtCleared++ },
        )

    private val primedNow get() = store.state.copy(primedBootCount = 4)

    // --- Wireless debugging debt (crash record) ---

    @Test fun recordIsWrittenBeforeTheWirelessOnWrite() = runTest {
        var owedAtOnWrite = false
        switches.beforeWirelessWrite = { on -> if (on) owedAtOnWrite = store.state.wirelessOffOwed }
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
        assertTrue(owedAtOnWrite)
        assertFalse(store.state.wirelessOffOwed)
    }

    @Test fun staleDebtWithWirelessOnIsSettledEvenWhenAlreadyPrimed() = runTest {
        store.state = primedNow.copy(wirelessOffOwed = true)
        switches.wireless = true
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
        assertEquals(listOf(false), switches.wirelessWrites)
        assertFalse(store.state.wirelessOffOwed)
    }

    @Test fun staleDebtForcesOffAfterAnAttemptThatFoundWirelessOn() = runTest {
        store.state = store.state.copy(wirelessOffOwed = true)
        switches.wireless = true
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
        assertEquals(1, adb.tlsCalls)
        assertEquals(false, switches.wirelessWrites.last())
        assertFalse(store.state.wirelessOffOwed)
    }

    @Test fun staleDebtIsSettledOnEveryOtherDecisionPath() = runTest {
        val c = coordinator()
        // WaitForKnownWifi
        probe.fp = "cafe"; store.state = store.state.copy(wirelessOffOwed = true)
        assertEquals(SetupOutcome.WaitingForKnownWifi, c.ensureReady(false))
        assertFalse(store.state.wirelessOffOwed)
        // NeedsPairing
        probe.fp = "home"; switches.permission = false; store.state = store.state.copy(wirelessOffOwed = true)
        assertEquals(SetupOutcome.NeedsPairing, c.ensureReady(false))
        assertFalse(store.state.wirelessOffOwed)
        // BackingOff
        switches.permission = true
        store.state = store.state.copy(wirelessOffOwed = true, refusal = Refusal("home", 3, NOW))
        assertEquals(SetupOutcome.WaitingForKnownWifi, c.ensureReady(false))
        assertFalse(store.state.wirelessOffOwed)
        // Wireless debugging was already off on each path, so each debt cleared without a write.
        assertTrue(switches.wirelessWrites.isEmpty())
        assertEquals(0, adb.tlsCalls)
    }

    @Test fun debtIsKeptWhenTheOffWriteFails() = runTest {
        store.state = store.state.copy(wirelessOffOwed = true)
        switches.wireless = true; switches.wirelessOffWriteResult = false
        assertTrue(coordinator().settleWirelessDebt())
        assertTrue(store.state.wirelessOffOwed)
        assertEquals(1, cannotSwitchOff)
    }

    @Test fun debtIsKeptWhenTheOffWriteAfterAnAttemptFails() = runTest {
        switches.wirelessOffWriteResult = false
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
        assertTrue(store.state.wirelessOffOwed)
        assertEquals(1, cannotSwitchOff)
    }

    @Test fun debtClearedAfterSuccessfulOffWrite() = runTest {
        store.state = store.state.copy(wirelessOffOwed = true)
        switches.wireless = true
        assertTrue(coordinator().settleWirelessDebt())
        assertFalse(store.state.wirelessOffOwed)
        assertFalse(switches.wireless)
        assertEquals(0, cannotSwitchOff)
    }

    @Test fun noDebtMeansOwnersWirelessDebuggingIsLeftAlone() = runTest {
        store.state = primedNow
        switches.wireless = true
        val c = coordinator()
        assertFalse(c.settleWirelessDebt())
        assertEquals(SetupOutcome.Ready, c.ensureReady(false))
        assertTrue(switches.wirelessWrites.isEmpty())
        assertTrue(switches.wireless)
    }

    // --- Debt grace period (post-pairing set-up must run first) ---

    private val graceMs = SetupCoordinator.DEBT_GRACE_MS

    @Test fun standaloneSettleLeavesAYoungDebtAlone() = runTest {
        store.state = store.state.copy(wirelessOffOwed = true, wirelessOffOwedSinceMs = NOW - graceMs + 1)
        switches.wireless = true
        assertFalse(coordinator().settleWirelessDebt())
        assertTrue(switches.wirelessWrites.isEmpty())
        assertEquals(0, cannotSwitchOff)
        assertTrue(store.state.wirelessOffOwed)
    }

    @Test fun standaloneSettleActsOnAnOldDebt() = runTest {
        store.state = store.state.copy(wirelessOffOwed = true, wirelessOffOwedSinceMs = NOW - graceMs)
        switches.wireless = true
        assertTrue(coordinator().settleWirelessDebt())
        assertEquals(listOf(false), switches.wirelessWrites)
        assertFalse(store.state.wirelessOffOwed)
        assertNull(store.state.wirelessOffOwedSinceMs)
    }

    @Test fun guardRunSettlesAYoungDebt() = runTest {
        store.state = store.state.copy(wirelessOffOwed = true, wirelessOffOwedSinceMs = NOW - graceMs + 1)
        switches.wireless = true
        assertTrue(coordinator().settleWirelessDebt(ignoreGrace = true))
        assertEquals(listOf(false), switches.wirelessWrites)
        assertFalse(store.state.wirelessOffOwed)
    }

    @Test fun debtWithWirelessAlreadyOffClearsWithoutAWrite() = runTest {
        switches.permission = false; switches.writesNeedPermission = true; switches.wireless = false
        store.state = store.state.copy(wirelessOffOwed = true, wirelessOffOwedSinceMs = NOW - graceMs)
        guard.armed = true
        assertTrue(coordinator().settleWirelessDebt())
        assertTrue(switches.wirelessWrites.isEmpty())
        assertEquals(0, cannotSwitchOff)
        assertFalse(store.state.wirelessOffOwed)
        assertNull(store.state.wirelessOffOwedSinceMs)
        assertFalse(store.state.wirelessLeftOnNotified)
        assertFalse(guard.armed)
        assertEquals(1, debtCleared)
    }

    @Test fun legacyDebtWithoutTimestampStaysOld() = runTest {
        store.state = store.state.copy(wirelessOffOwed = true, wirelessOffOwedSinceMs = null)
        var sinceAtOnWrite: Long? = -1
        switches.beforeWirelessWrite = { on -> if (on) sinceAtOnWrite = store.state.wirelessOffOwedSinceMs }
        switches.wirelessOffWriteResult = false // keep the debt after the attempt
        coordinator().ensureReady(false)
        assertNull("re-recording must not give a legacy debt a fresh time", sinceAtOnWrite)
        assertNull(store.state.wirelessOffOwedSinceMs)
    }

    @Test fun clockMovedBackwardsDoesNotExtendTheGracePeriod() = runTest {
        store.state = store.state.copy(wirelessOffOwed = true, wirelessOffOwedSinceMs = NOW + 10 * 60_000)
        switches.wireless = true
        assertTrue(coordinator().settleWirelessDebt())
        assertEquals(listOf(false), switches.wirelessWrites)
        assertFalse(store.state.wirelessOffOwed)
    }

    @Test fun standaloneSettleOfAnOldDebtThatCannotBeWrittenPrompts() = runTest {
        store.state = store.state.copy(wirelessOffOwed = true, wirelessOffOwedSinceMs = NOW - graceMs)
        switches.wireless = true; switches.wirelessOffWriteResult = false
        coordinator().settleWirelessDebt()
        assertEquals(1, cannotSwitchOff)
    }

    @Test fun firstPairingDoesNotPromptBeforeSetUpRan() = runTest {
        switches.permission = false; switches.writesNeedPermission = true; switches.wireless = true
        adb.grantSetsPermissionOn = switches
        store.state = store.state.owingWirelessOffAfterPairing(NOW)
        val c = coordinator()
        assertFalse(c.settleWirelessDebt())
        assertEquals(SetupOutcome.Ready, c.ensureReady(ownerPresent = true, afterPairing = true))
        assertEquals(0, cannotSwitchOff)
        assertEquals(listOf(false), switches.wirelessWrites)
        assertFalse(switches.wireless)
        assertFalse(store.state.wirelessOffOwed)
    }

    @Test fun debtClearedCancelsTheLeftOnNotification() = runTest {
        store.state = store.state.copy(wirelessOffOwed = true, wirelessLeftOnNotified = true)
        val c = coordinator()
        assertEquals(0, debtCleared)
        c.settleWirelessDebt()
        assertEquals(1, debtCleared)
    }

    @Test fun debtNotClearedDoesNotCancelTheNotification() = runTest {
        store.state = store.state.copy(wirelessOffOwed = true)
        switches.wireless = true; switches.wirelessOffWriteResult = false
        coordinator().settleWirelessDebt()
        assertEquals(0, debtCleared)
    }

    @Test fun newPairingResetsTheNotifiedFlag() = runTest {
        store.state = store.state.copy(wirelessOffOwed = true, wirelessLeftOnNotified = true)
        store.state = store.state.owingWirelessOffAfterPairing(NOW)
        assertFalse(store.state.wirelessLeftOnNotified)
        assertEquals(NOW, store.state.wirelessOffOwedSinceMs)
        // ... so a failed switch-off after the new pairing's set-up tells the owner again.
        switches.wireless = true; switches.wirelessOffWriteResult = false
        coordinator().ensureReady(ownerPresent = true, afterPairing = true)
        assertEquals(1, cannotSwitchOff)
    }

    @Test fun debtRecordedByAnAttemptCarriesItsTime() = runTest {
        var sinceAtOnWrite: Long? = null
        switches.beforeWirelessWrite = { on -> if (on) sinceAtOnWrite = store.state.wirelessOffOwedSinceMs }
        coordinator().ensureReady(false)
        assertEquals(NOW, sinceAtOnWrite)
        assertNull(store.state.wirelessOffOwedSinceMs)
    }

    // --- After pairing ---

    @Test fun afterPairingWhenAlreadyPrimedStillSwitchesWirelessOff() = runTest {
        store.state = primedNow.copy(wirelessOffOwed = true)
        switches.wireless = true
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(ownerPresent = true, afterPairing = true))
        assertEquals(listOf(false), switches.wirelessWrites)
        assertFalse(store.state.wirelessOffOwed)
    }

    @Test fun cannotSwitchOffNotifiesOnce() = runTest {
        store.state = store.state.copy(wirelessOffOwed = true)
        switches.wireless = true; switches.wirelessOffWriteResult = false
        val c = coordinator()
        c.settleWirelessDebt()
        c.settleWirelessDebt()
        assertEquals(1, cannotSwitchOff)
    }

    @Test fun aNewDebtAfterTheOldOneClearedNotifiesAgain() = runTest {
        store.state = store.state.copy(wirelessOffOwed = true)
        switches.wireless = true; switches.wirelessOffWriteResult = false
        val c = coordinator()
        c.settleWirelessDebt()
        switches.wirelessOffWriteResult = true
        c.settleWirelessDebt()
        assertFalse(store.state.wirelessLeftOnNotified)
        store.state = store.state.copy(wirelessOffOwed = true)
        switches.wireless = true; switches.wirelessOffWriteResult = false
        c.settleWirelessDebt()
        assertEquals(2, cannotSwitchOff)
    }

    // --- Recovery guard ---

    @Test fun wirelessGuardIsArmedBeforeTheOnWriteAndDisarmedWhenTheDebtClears() = runTest {
        var armedAtOnWrite = false
        switches.beforeWirelessWrite = { on -> if (on) armedAtOnWrite = guard.armed }
        coordinator().ensureReady(false)
        assertTrue(armedAtOnWrite)
        assertFalse(guard.armed)
    }

    @Test fun wirelessGuardStaysArmedWhenTheOffWriteFails() = runTest {
        switches.wirelessOffWriteResult = false
        coordinator().ensureReady(false)
        assertTrue(guard.armed)
    }

    @Test fun wirelessGuardIsNotArmedForTheOwnersWirelessDebugging() = runTest {
        switches.wireless = true
        coordinator().ensureReady(false)
        assertTrue(guard.calls.isEmpty())
    }

    @Test fun settlingADebtDisarmsTheGuard() = runTest {
        store.state = store.state.copy(wirelessOffOwed = true)
        guard.armed = true
        coordinator().settleWirelessDebt()
        assertFalse(guard.armed)
    }

    // --- Lost pairing ---

    @Test fun primedButPermissionGoneNeedsPairing() = runTest {
        store.state = primedNow
        switches.permission = false
        assertEquals(SetupOutcome.NeedsPairing, coordinator().ensureReady(false))
        assertTrue(switches.wirelessWrites.isEmpty())
    }

    @Test fun primedButPairingLostAttemptsWithOwnerPresentAndReportsNeedsPairing() = runTest {
        store.state = primedNow.copy(pairingLost = true)
        adb.tls = TlsResult.PairingRequired
        assertEquals(SetupOutcome.NeedsPairing, coordinator().ensureReady(true))
        assertEquals(1, adb.tlsCalls)
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun lostPairingUnattendedDoesNotTouchWirelessDebugging() = runTest {
        store.state = primedNow.copy(pairingLost = true)
        val c = coordinator()
        assertEquals(SetupOutcome.NeedsPairing, c.ensureReady(false))
        store.state = store.state.copy(primedBootCount = null)
        assertEquals(SetupOutcome.NeedsPairing, c.ensureReady(false))
        assertTrue(switches.wirelessWrites.isEmpty())
        assertEquals(0, adb.tlsCalls)
    }

    @Test fun lostPairingUnattendedStillSettlesADebt() = runTest {
        store.state = store.state.copy(pairingLost = true, wirelessOffOwed = true)
        switches.wireless = true
        assertEquals(SetupOutcome.NeedsPairing, coordinator().ensureReady(false))
        assertEquals(listOf(false), switches.wirelessWrites)
        assertEquals(0, adb.tlsCalls)
    }

    @Test fun lostPairingUnattendedStillSwitchesOffALateDialogAnswer() = runTest {
        store.state = store.state.copy(pairingLost = true, refusal = Refusal("home", 1, 0))
        switches.wireless = true
        assertEquals(SetupOutcome.NeedsPairing, coordinator().ensureReady(false))
        assertEquals(listOf(false), switches.wirelessWrites)
        assertEquals(0, adb.tlsCalls)
    }

    @Test fun lostPairingWithOwnerPresentStillAttempts() = runTest {
        store.state = primedNow.copy(pairingLost = true)
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(true))
        assertEquals(1, adb.tlsCalls)
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun successfulSetupClearsPairingLost() = runTest {
        store.state = primedNow.copy(pairingLost = true)
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(true))
        assertFalse(store.state.pairingLost)
        assertEquals(0, store.state.portMisses)
    }

    // --- Failure back-off and log volume ---

    @Test fun waitingIsLoggedOnceAcrossRepeatedChecks() = runTest {
        probe.fp = "cafe"
        val c = coordinator()
        repeat(3) { c.ensureReady(false) }
        assertEquals(1, logs.count { it == "Set-up waits for a known Wi-Fi network" })
    }

    @Test fun waitingIsLoggedAgainAfterADifferentOutcome() = runTest {
        val c = coordinator()
        probe.fp = "cafe"; c.ensureReady(false)
        probe.fp = "home"; c.ensureReady(true)
        probe.fp = "cafe"; switches.boot = 5; c.ensureReady(false)
        assertEquals(2, logs.count { it == "Set-up waits for a known Wi-Fi network" })
    }

    @Test fun failedOutcomeIncrementsFailuresAndReadyResetsThem() = runTest {
        adb.tls = TlsResult.Unreachable("no endpoint")
        val c = coordinator()
        assertTrue(c.ensureReady(false) is SetupOutcome.Failed)
        assertEquals(1, store.state.setupFailures)
        assertEquals(NOW, store.state.lastSetupFailureAtMs)
        assertTrue(c.ensureReady(false) is SetupOutcome.Failed) // first failure: retry at the next check
        assertEquals(2, store.state.setupFailures)
        adb.tls = TlsResult.Ok
        assertEquals(SetupOutcome.Ready, c.ensureReady(true)) // owner present ignores the back-off
        assertEquals(0, store.state.setupFailures)
        assertNull(store.state.lastSetupFailureAtMs)
    }

    @Test fun failureBackoffSkipsAnUnattendedAttempt() = runTest {
        store.state = store.state.copy(setupFailures = 2, lastSetupFailureAtMs = NOW)
        assertEquals(SetupOutcome.WaitingForKnownWifi, coordinator().ensureReady(false))
        assertEquals(0, adb.tlsCalls)
        assertTrue(switches.wirelessWrites.isEmpty())
    }

    @Test fun everyFailedOutcomeIsLogged() = runTest {
        adb.tls = TlsResult.Unreachable("no endpoint")
        val c = coordinator()
        c.ensureReady(false); c.ensureReady(false)
        assertEquals(2, logs.count { it == "Set-up failed: could not reach adb" })
    }

    @Test fun unreachableWhileBlockedLogsBlocked() = runTest {
        switches.background = false
        localAdb.blocked = true
        adb.tls = TlsResult.Unreachable("failed to connect to /127.0.0.1 (port 37000)")
        assertTrue(coordinator().ensureReady(false) is SetupOutcome.Failed)
        assertTrue("Set-up failed: blocked by battery optimisation" in logs)
        assertTrue(logs.none { it == "Set-up failed: could not reach adb" })
        assertEquals(listOf(true, false), switches.wirelessWrites)
    }

    @Test fun unreachableWhileNotBlockedLogsCouldNotReachAdb() = runTest {
        // Not exempt, but the loopback works: the flag is not what decides.
        switches.background = false
        localAdb.blocked = false
        adb.tls = TlsResult.Unreachable("failed to connect to /127.0.0.1 (port 37000)")
        assertTrue(coordinator().ensureReady(false) is SetupOutcome.Failed)
        assertTrue("Set-up failed: could not reach adb" in logs)
        assertTrue(logs.none { "battery" in it })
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

    @Test fun setUpDoesNotRequestPrivilegesWhenBothAreHeld() = runTest {
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
        assertEquals(0, adb.grantCalls)
    }

    @Test fun setUpRequestsPrivilegesWhenOnlyTheExemptionIsMissing() = runTest {
        switches.background = false
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
        assertEquals(1, adb.grantCalls)
    }

    @Test fun setUpDoesNotFailWhenTheExemptionIsNotObtained() = runTest {
        // The grant ran but the app is still not on the allowlist afterwards.
        switches.background = false
        assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
        assertEquals(4, store.state.primedBootCount)
        assertEquals(listOf(true, false), switches.wirelessWrites)
        assertTrue(logs.none { "battery" in it })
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

    @Test fun rollbackRunsBeforeDisconnectAndWirelessOff() = runTest {
        localAdb.opensAfterEnable = false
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
        localAdb.opensAfterEnable = false; adb.dropTcpModeThrows = true
        assertTrue(coordinator().ensureReady(false) is SetupOutcome.Failed)
        assertEquals(listOf(true, false), switches.wirelessWrites)
        assertEquals(1, adb.disconnectCalls)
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
