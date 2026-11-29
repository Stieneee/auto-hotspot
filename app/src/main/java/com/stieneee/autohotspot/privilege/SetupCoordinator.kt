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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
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
    /** Runs adb work detached, so a stuck blocking call cannot hold up clean-up. */
    private val workScope: CoroutineScope,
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

    /**
     * [outcome] may carry detail for callers; [logText] is fixed, single-line, and safe to log.
     * [persist] is run by the caller, never by the detached job, so a job that outlived its
     * deadline cannot change stored state.
     */
    private class Step(
        val outcome: SetupOutcome,
        val logText: String,
        val persist: (suspend () -> Unit)? = null,
    )

    private fun failed(msg: String, logText: String) = Step(SetupOutcome.Failed(msg), "Set-up failed: $logText")

    /** Runs [block] detached; null on timeout. Never waits for a job that is stuck. */
    private suspend fun <T> detached(deadlineMs: Long, block: suspend () -> T): T? {
        // Failures travel as a value so they surface here, not in the work scope.
        val job = workScope.async { runCatching { block() } }
        try {
            return withTimeoutOrNull(deadlineMs) { job.await() }?.getOrThrow()
        } finally {
            job.cancel()
        }
    }

    private suspend fun attempt(
        decision: SetupDecision.Attempt,
        fingerprint: String?,
        afterPairing: Boolean,
    ): SetupOutcome {
        log("Set-up started")
        // One-way gate: IDLE -> REQUESTED (the job may send tcpip:5555) or IDLE -> ABANDONED
        // (clean-up has started; the job may never send it).
        val tcpGate = AtomicInteger(IDLE)
        var step: Step? = null
        try {
            step = try {
                // Settings writes, reads and delays run here, in order, never detached: the "on"
                // write must be finished before clean-up can write "off".
                val early = if (decision.switchWirelessOn) switchWirelessOn(fingerprint) else null
                val done = early
                    ?: detached(SETUP_DEADLINE_MS) { runAdbSetup(fingerprint) { tcpGate.compareAndSet(IDLE, REQUESTED) } }
                done?.also { it.persist?.invoke() } ?: failed("timed out", "timed out")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e.message ?: e.toString(), "unexpected error (${e::class.java.simpleName})")
            }
        } finally {
            // Before reading the gate: from here on a job we stopped waiting for can never send
            // the request. If this fails, the request was (or is being) sent and rollback follows.
            tcpGate.compareAndSet(IDLE, ABANDONED)
            withContext(NonCancellable) {
                // Order matters: the rollback reconnects over TLS, which needs Wireless debugging on.
                if (tcpGate.get() == REQUESTED && step?.outcome != SetupOutcome.Ready) {
                    val exposure = (step?.outcome as? SetupOutcome.Failed)?.msg == NOT_RESTRICTED
                    val stillOpen = runCatching {
                        detached(ROLLBACK_DEADLINE_MS) {
                            runCatching { adb.dropTcpMode() }
                            if (exposure) {
                                delay(RECHECK_DELAY_MS)
                                adb.listenerReachableOffLoopback()
                            } else {
                                false
                            }
                        }
                    }.getOrNull()
                    // A rollback that could not be confirmed (timed out or threw) counts as not closed.
                    if (exposure && stillOpen != false) log("Set-up failed: debugging port could not be closed")
                }
                runCatching { detached(DISCONNECT_DEADLINE_MS) { adb.disconnect() } }
                if (decision.switchWirelessOffAfter || afterPairing) {
                    runCatching { switches.setWirelessDebugging(false) }
                }
            }
        }
        log(step.logText)
        return step.outcome
    }

    /**
     * Switches Wireless debugging on and waits for it to hold or for the owner's answer (bounded
     * by [DIALOG_WAIT_MS]). Null means carry on; otherwise the step to finish with.
     */
    private suspend fun switchWirelessOn(fingerprint: String?): Step? {
        if (!switches.setWirelessDebugging(true)) {
            return failed("could not switch Wireless debugging on", "could not switch Wireless debugging on")
        }
        delay(HOLD_CHECK_MS)
        if (switches.wirelessDebuggingOn() || awaitOwnerAnswer()) return null
        val at = now()
        return Step(SetupOutcome.Refused, "Set-up refused: Wireless debugging was not allowed") {
            if (fingerprint != null) {
                store.update { it.copy(refusal = SetupPolicy.afterRefusal(it.refusal, fingerprint, at)) }
            }
        }
    }

    /** The adb work, run detached. Reads and probes only; stored state is [Step.persist]. */
    private suspend fun runAdbSetup(fingerprint: String?, mayRequestTcp: () -> Boolean): Step {
        when (val tls = adb.connectTls(TLS_TIMEOUT_MS)) {
            TlsResult.Ok -> Unit
            TlsResult.PairingRequired -> return Step(SetupOutcome.NeedsPairing, "Set-up needs pairing")
            is TlsResult.Unreachable -> return failed(tls.msg, "could not reach adb")
        }
        if (!switches.hasPermission()) {
            adb.grantPermission()
            if (!switches.hasPermission()) return failed("permission not granted", "permission not granted")
        }
        if (!adb.enableListener(mayRequestTcp)) return failed("listener did not open", "debugging port did not open")
        if (!localAdb.awaitPort(open = true, LISTENER_BUDGET_MS)) {
            return failed("listener did not open", "debugging port did not open")
        }
        if (adb.listenerReachableOffLoopback()) return failed(NOT_RESTRICTED, NOT_RESTRICTED)
        val boot = switches.bootCount()
        val at = now()
        return Step(SetupOutcome.Ready, "Set-up finished") {
            store.update {
                it.copy(
                    primedBootCount = boot,
                    knownNetworks = if (fingerprint != null) it.knownNetworks + fingerprint else it.knownNetworks,
                    refusal = null,
                    lastSessionAtMs = at,
                )
            }
        }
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
        const val SETUP_DEADLINE_MS = 120_000L
        const val ROLLBACK_DEADLINE_MS = 15_000L
        const val DISCONNECT_DEADLINE_MS = 5_000L
        private const val RECHECK_DELAY_MS = 1_500L
        private const val POLL_MS = 1_000L
        private const val IDLE = 0
        private const val REQUESTED = 1
        private const val ABANDONED = 2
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
                workScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
            )
        }
    }
}
