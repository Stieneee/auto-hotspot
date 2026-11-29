package com.stieneee.autohotspot.privilege

import android.content.Context
import com.stieneee.autohotspot.core.ActivityEventType
import com.stieneee.autohotspot.core.ReadinessPolicy
import com.stieneee.autohotspot.core.SetupDecision
import com.stieneee.autohotspot.core.SetupInputs
import com.stieneee.autohotspot.core.SetupPolicy
import com.stieneee.autohotspot.data.ActivityLog
import com.stieneee.autohotspot.data.DataStorePrivilegeStateStore
import com.stieneee.autohotspot.data.PrivilegeStateStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface SetupOutcome {
    data object Ready : SetupOutcome
    data object NeedsPairing : SetupOutcome
    /** Also returned while backing off after a refused dialog. */
    data object WaitingForKnownWifi : SetupOutcome
    data object Refused : SetupOutcome
    data class Failed(val msg: String) : SetupOutcome
}

/**
 * The once-per-boot set-up: adb over TLS (needs Wireless debugging), grant the permission if
 * missing, open the plain TCP listener, put Wireless debugging back. Wireless debugging is
 * switched off again on every path where this class switched it on (or was told to after pairing).
 */
class SetupCoordinator(
    private val switches: DebugSwitches,
    private val probe: NetworkProbe,
    private val adb: SetupAdb,
    private val localAdb: LocalAdb,
    private val store: PrivilegeStateStore,
    private val log: (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun ensureReady(ownerPresent: Boolean, afterPairing: Boolean = false): SetupOutcome =
        PrivilegeLock.mutex.withLock {
            val state = store.current()
            val bootCount = switches.bootCount()
            val fingerprint = probe.fingerprint()
            val decision = SetupPolicy.decide(
                SetupInputs(
                    primed = ReadinessPolicy.isPrimed(state, bootCount),
                    hasPermission = switches.hasPermission(),
                    wirelessDebuggingOn = switches.wirelessDebuggingOn(),
                    onWifi = probe.onWifi(),
                    fingerprint = fingerprint,
                    knownNetworks = state.knownNetworks,
                    refusal = state.refusal,
                    ownerPresent = ownerPresent,
                    nowMs = now(),
                ),
            )
            // Only after deciding: a stored refusal is what tells a late answer from the owner's own.
            if (ownerPresent) store.update { it.copy(refusal = null) }
            when (decision) {
                SetupDecision.AlreadyPrimed -> SetupOutcome.Ready
                SetupDecision.NeedsPairing -> SetupOutcome.NeedsPairing
                SetupDecision.WaitForKnownWifi, SetupDecision.BackingOff -> {
                    log("Set-up waits for a known Wi-Fi network")
                    SetupOutcome.WaitingForKnownWifi
                }
                is SetupDecision.Attempt -> attempt(decision, fingerprint, afterPairing)
            }
        }

    /** [outcome] may carry detail for callers; [logText] is fixed, single-line, and safe to log. */
    private class Step(val outcome: SetupOutcome, val logText: String)

    private fun failed(msg: String, logText: String) = Step(SetupOutcome.Failed(msg), "Set-up failed: $logText")

    private suspend fun attempt(
        decision: SetupDecision.Attempt,
        fingerprint: String?,
        afterPairing: Boolean,
    ): SetupOutcome {
        log("Set-up started")
        var tcpRequested = false
        var step: Step? = null
        try {
            step = try {
                runSetup(decision, fingerprint) { tcpRequested = true }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e.message ?: e.toString(), "unexpected error (${e::class.java.simpleName})")
            }
        } finally {
            withContext(NonCancellable) {
                // Order matters: the rollback reconnects over TLS, which needs Wireless debugging on.
                if (tcpRequested && step?.outcome != SetupOutcome.Ready) {
                    runCatching { adb.dropTcpMode() }
                    if ((step?.outcome as? SetupOutcome.Failed)?.msg == NOT_RESTRICTED &&
                        runCatching { adb.listenerReachableOffLoopback() }.getOrDefault(true)
                    ) {
                        log("Set-up failed: debugging port could not be closed")
                    }
                }
                runCatching { adb.disconnect() }
                if (decision.switchWirelessOffAfter || afterPairing) {
                    runCatching { switches.setWirelessDebugging(false) }
                }
            }
        }
        log(step.logText)
        return step.outcome
    }

    private suspend fun runSetup(
        decision: SetupDecision.Attempt,
        fingerprint: String?,
        onTcpRequested: () -> Unit,
    ): Step {
        if (decision.switchWirelessOn) {
            if (!switches.setWirelessDebugging(true)) {
                return failed("could not switch Wireless debugging on", "could not switch Wireless debugging on")
            }
            delay(HOLD_CHECK_MS)
            if (!switches.wirelessDebuggingOn() && !awaitOwnerAnswer()) {
                if (fingerprint != null) {
                    store.update { it.copy(refusal = SetupPolicy.afterRefusal(it.refusal, fingerprint, now())) }
                }
                return Step(SetupOutcome.Refused, "Set-up refused: Wireless debugging was not allowed")
            }
        }
        when (val tls = adb.connectTls(TLS_TIMEOUT_MS)) {
            TlsResult.Ok -> Unit
            TlsResult.PairingRequired -> return Step(SetupOutcome.NeedsPairing, "Set-up needs pairing")
            is TlsResult.Unreachable -> return failed(tls.msg, "could not reach adb")
        }
        if (!switches.hasPermission()) {
            adb.grantPermission()
            if (!switches.hasPermission()) return failed("permission not granted", "permission not granted")
        }
        if (!adb.enableListener()) return failed("listener did not open", "debugging port did not open")
        onTcpRequested()
        if (!localAdb.awaitPort(open = true, LISTENER_BUDGET_MS)) {
            return failed("listener did not open", "debugging port did not open")
        }
        if (adb.listenerReachableOffLoopback()) return failed(NOT_RESTRICTED, NOT_RESTRICTED)
        val boot = switches.bootCount()
        val at = now()
        store.update {
            it.copy(
                primedBootCount = boot,
                knownNetworks = if (fingerprint != null) it.knownNetworks + fingerprint else it.knownNetworks,
                refusal = null,
                lastSessionAtMs = at,
            )
        }
        return Step(SetupOutcome.Ready, "Set-up finished")
    }

    private suspend fun awaitOwnerAnswer(): Boolean {
        var waited = 0L
        while (waited < DIALOG_WAIT_MS) {
            delay(POLL_MS)
            waited += POLL_MS
            if (switches.wirelessDebuggingOn()) return true
        }
        return false
    }

    companion object {
        const val HOLD_CHECK_MS = 1_500L
        const val DIALOG_WAIT_MS = 60_000L
        const val TLS_TIMEOUT_MS = 15_000L
        const val LISTENER_BUDGET_MS = 5_000L
        private const val POLL_MS = 1_000L
        private const val NOT_RESTRICTED = "debugging port is not restricted to the phone"

        fun create(context: Context): SetupCoordinator {
            val app = context.applicationContext
            return SetupCoordinator(
                SystemDebugSwitches(app),
                SystemNetworkProbe(app),
                LibadbSetupAdb(app),
                LibadbLocalAdb(app),
                DataStorePrivilegeStateStore(app),
                log = { ActivityLog.log(app, ActivityEventType.ARM, it) },
            )
        }
    }
}
