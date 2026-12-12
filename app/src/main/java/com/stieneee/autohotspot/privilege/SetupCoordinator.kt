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
import com.stieneee.autohotspot.trigger.SetupScheduler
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
 * The once-per-boot set-up: adb over TLS (needs Wireless debugging), grant the permission and
 * the battery-optimisation exemption if either is missing, open the plain TCP listener, put
 * Wireless debugging back. Wireless debugging is switched off again on every path where this class switched it on (or was told to after pairing).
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
    /** Told when Wireless debugging is owed off but the write was refused (no permission). */
    private val onCannotSwitchOff: () -> Unit = {},
    private val guard: RecoveryGuard = RecoveryGuard.None,
    /** Told when an owed switch-off has been done, so a "could not switch off" prompt can go. */
    private val onDebtCleared: () -> Unit = {},
) {
    /**
     * Standalone settle (start-up, the recovery guard's run, the background check): switches
     * Wireless debugging off if a persisted record says the app owes it, e.g. after a crash
     * mid-set-up or a pairing whose set-up never ran. A debt younger than [DEBT_GRACE_MS] is left
     * alone, because the post-pairing set-up that will settle it may not have run yet.
     * [ignoreGrace] is for the recovery guard's one-shot run only: it fires after the grace period
     * in normal timing, and must not be dropped if a clock step makes the debt look young. Returns
     * true when the debt was acted on. A refused write keeps the record and tells the owner (once
     * per debt).
     */
    suspend fun settleWirelessDebt(ignoreGrace: Boolean = false): Boolean = PrivilegeLock.mutex.withLock {
        val state = store.current()
        if (!state.wirelessOffOwed) return@withLock false
        val since = state.wirelessOffOwedSinceMs
        // A negative age (the clock moved backwards) counts as expired, never as young forever.
        if (!ignoreGrace && since != null && now() - since in 0 until DEBT_GRACE_MS) return@withLock false
        settleLocked()
    }

    private suspend fun settleLocked(): Boolean {
        if (!store.current().wirelessOffOwed) return false
        // Already off (this read needs no permission): the debt is paid, and a write that would be
        // refused without the permission must not be retried on every check.
        if (!runCatching { switches.wirelessDebuggingOn() }.getOrDefault(true)) {
            clearDebt()
        } else {
            switchWirelessOff()
        }
        return true
    }

    private suspend fun clearDebt() {
        store.update {
            it.copy(wirelessOffOwed = false, wirelessOffOwedSinceMs = null, wirelessLeftOnNotified = false)
        }
        runCatching { guard.disarm() }
        runCatching { onDebtCleared() }
    }

    /** The off-write for an owed switch-off; clears the record only when the write succeeded. */
    private suspend fun switchWirelessOff() {
        val off = runCatching { switches.setWirelessDebugging(false) }.getOrDefault(false)
        if (!store.current().wirelessOffOwed) return
        if (off) {
            clearDebt()
        } else if (!store.current().wirelessLeftOnNotified) {
            runCatching { onCannotSwitchOff() }
            store.update { it.copy(wirelessLeftOnNotified = true) }
        }
    }

    /** Records the debt before Wireless debugging is (or stays) on for the app's sake. */
    private suspend fun oweWirelessOff() {
        val at = now()
        // An existing debt keeps its time (none, for a legacy record, which therefore stays old);
        // a new one starts now.
        store.update {
            it.copy(wirelessOffOwed = true, wirelessOffOwedSinceMs = if (it.wirelessOffOwed) it.wirelessOffOwedSinceMs else at)
        }
        runCatching { guard.arm() }
    }

    /**
     * Writes a set-up line unless it repeats the last one, so periodic checks do not flood the
     * log. [force] lines (an attempt starting, any failure) are always written.
     */
    private suspend fun logLine(text: String, force: Boolean = false) {
        if (!force && store.current().lastLoggedSetupOutcome == text) return
        log(text)
        store.update { it.copy(lastLoggedSetupOutcome = text) }
    }

    suspend fun ensureReady(ownerPresent: Boolean, afterPairing: Boolean = false): SetupOutcome =
        PrivilegeLock.mutex.withLock {
            val state = store.current()
            val bootCount = switches.bootCount()
            val fingerprint = probe.fingerprint()
            val hasPermission = switches.hasPermission()
            val decision = SetupPolicy.decide(
                SetupInputs(
                    // A lost permission or key means sessions cannot run, whatever the boot count.
                    primed = ReadinessPolicy.isPrimed(state, bootCount) && hasPermission && !state.pairingLost,
                    hasPermission = hasPermission,
                    wirelessDebuggingOn = switches.wirelessDebuggingOn(),
                    onWifi = probe.onWifi(),
                    fingerprint = fingerprint,
                    knownNetworks = state.knownNetworks,
                    refusal = state.refusal,
                    ownerPresent = ownerPresent,
                    nowMs = now(),
                    setupFailures = state.setupFailures,
                    lastSetupFailureAtMs = state.lastSetupFailureAtMs,
                ),
            )
            // Only after deciding: a stored refusal is what tells a late answer from the owner's own.
            if (ownerPresent) store.update { it.copy(refusal = null) }
            // Only a new pairing fixes a lost key, so an unattended check does not try (and toggle
            // Wireless debugging) every time. A late answer to our own dialog is still owed off.
            if (state.pairingLost && !ownerPresent) {
                if (decision is SetupDecision.Attempt && !decision.switchWirelessOn && decision.switchWirelessOffAfter) {
                    oweWirelessOff()
                }
                settleLocked()
                return@withLock SetupOutcome.NeedsPairing
            }
            // An owed switch-off is honoured on every path before returning.
            when (decision) {
                SetupDecision.AlreadyPrimed -> { settleLocked(); SetupOutcome.Ready }
                SetupDecision.NeedsPairing -> { settleLocked(); SetupOutcome.NeedsPairing }
                SetupDecision.WaitForKnownWifi, SetupDecision.BackingOff -> {
                    settleLocked()
                    logLine("Set-up waits for a known Wi-Fi network")
                    SetupOutcome.WaitingForKnownWifi
                }
                is SetupDecision.Attempt ->
                    attempt(decision, fingerprint, afterPairing, owedAtEntry = state.wirelessOffOwed)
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
        owedAtEntry: Boolean,
    ): SetupOutcome {
        val offAfter = decision.switchWirelessOffAfter || afterPairing || owedAtEntry
        logLine("Set-up started", force = true)
        // One-way gate: IDLE -> REQUESTED (the job may send tcpip:5555) or IDLE -> ABANDONED
        // (clean-up has started; the job may never send it).
        val tcpGate = AtomicInteger(IDLE)
        var step: Step? = null
        try {
            // Before the on-write: a crash from here on leaves a record the next run settles.
            if (offAfter) oweWirelessOff()
            step = try {
                // Settings writes, reads and delays run here, in order, never detached: the "on"
                // write must be finished before clean-up can write "off".
                val early = if (decision.switchWirelessOn) switchWirelessOn(fingerprint, owedAtEntry) else null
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
                    runCatching { detached(ROLLBACK_DEADLINE_MS) { adb.dropTcpMode() } }
                }
                runCatching { detached(DISCONNECT_DEADLINE_MS) { adb.disconnect() } }
                if (offAfter) runCatching { switchWirelessOff() }
            }
        }
        val outcome = step.outcome
        if (outcome is SetupOutcome.Failed) {
            val at = now()
            store.update { it.copy(setupFailures = it.setupFailures + 1, lastSetupFailureAtMs = at) }
        }
        logLine(step.logText, force = outcome is SetupOutcome.Failed)
        return outcome
    }

    /**
     * Switches Wireless debugging on and waits for it to hold or for the owner's answer (bounded
     * by [DIALOG_WAIT_MS]). Null means carry on; otherwise the step to finish with.
     */
    private suspend fun switchWirelessOn(fingerprint: String?, owedAtEntry: Boolean): Step? {
        if (!switches.setWirelessDebugging(true)) {
            // Nothing came on, so this attempt owes nothing (an older debt, if any, stands).
            if (!owedAtEntry) store.update { it.copy(wirelessOffOwed = false, wirelessOffOwedSinceMs = null) }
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
            // Android's background network block also stops this connect; say so when the
            // app's own loopback self-test fails right now.
            is TlsResult.Unreachable -> return failed(
                tls.msg,
                if (runCatching { localAdb.loopbackBlocked() }.getOrDefault(false)) PrivilegedSession.BLOCKED
                else "could not reach adb",
            )
        }
        // The exemption is asked for alongside the permission; set-up does not depend on getting it.
        if (!switches.hasPermission() || !runCatching { switches.backgroundAllowed() }.getOrDefault(true)) {
            adb.grantPrivileges()
            if (!switches.hasPermission()) return failed("permission not granted", "permission not granted")
        }
        if (!adb.enableListener(mayRequestTcp)) return failed("listener did not open", "debugging port did not open")
        if (!localAdb.awaitPort(open = true, LISTENER_BUDGET_MS)) {
            return failed("listener did not open", "debugging port did not open")
        }
        val boot = switches.bootCount()
        val at = now()
        return Step(SetupOutcome.Ready, "Set-up finished") {
            store.update {
                it.copy(
                    primedBootCount = boot,
                    knownNetworks = if (fingerprint != null) it.knownNetworks + fingerprint else it.knownNetworks,
                    refusal = null,
                    lastSessionAtMs = at,
                    pairingLost = false,
                    portMisses = 0,
                    setupFailures = 0,
                    lastSetupFailureAtMs = null,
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
        /** A standalone settle leaves a debt this young alone: its set-up may not have run yet. */
        const val DEBT_GRACE_MS = 90_000L
        const val HOLD_CHECK_MS = 1_500L
        const val DIALOG_WAIT_MS = 60_000L
        const val TLS_TIMEOUT_MS = 15_000L
        const val LISTENER_BUDGET_MS = 5_000L
        const val SETUP_DEADLINE_MS = 120_000L
        const val ROLLBACK_DEADLINE_MS = 15_000L
        const val DISCONNECT_DEADLINE_MS = 5_000L
        private const val POLL_MS = 1_000L
        private const val IDLE = 0
        private const val REQUESTED = 1
        private const val ABANDONED = 2

        fun create(context: Context, guard: RecoveryGuard? = null): SetupCoordinator {
            val app = context.applicationContext
            return SetupCoordinator(
                SystemDebugSwitches(app),
                SystemNetworkProbe(app),
                LibadbSetupAdb(app),
                LibadbLocalAdb(app),
                DataStorePrivilegeStateStore(app),
                log = { ActivityLog.log(app, ActivityEventType.ARM, it) },
                workScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
                onCannotSwitchOff = { NotificationFallback.postEnablePrompt(app, FallbackPrompt.WIRELESS_LEFT_ON) },
                onDebtCleared = { NotificationFallback.cancel(app, FallbackPrompt.WIRELESS_LEFT_ON) },
                guard = guard ?: SetupScheduler.recoveryGuard(app, SetupScheduler.WIRELESS_RECOVERY),
            )
        }
    }
}
