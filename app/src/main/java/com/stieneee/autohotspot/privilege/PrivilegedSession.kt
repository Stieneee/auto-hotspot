package com.stieneee.autohotspot.privilege

import android.content.Context
import com.stieneee.autohotspot.core.PrivilegeState
import com.stieneee.autohotspot.core.ReadinessPolicy
import com.stieneee.autohotspot.data.DataStorePrivilegeStateStore
import com.stieneee.autohotspot.data.PrivilegeStateStore
import com.stieneee.autohotspot.trigger.SetupScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

sealed interface SessionResult<out T> {
    data class Done<T>(val value: T) : SessionResult<T>
    data object NotPrimed : SessionResult<Nothing>
    data object NeedsPairing : SessionResult<Nothing>
    data class Failed(val msg: String) : SessionResult<Nothing>
}

interface HotspotSessions {
    suspend fun <T> run(block: suspend (Hotspot) -> T): SessionResult<T>
}

/**
 * A deadline for crash recovery: armed before the app switches debugging on, disarmed once it is
 * off again. If the process dies in between, the armed work starts it again to recover. Failures
 * are the implementation's to swallow; callers also never let one fail a session.
 */
interface RecoveryGuard {
    fun arm()
    fun disarm()

    companion object {
        val None: RecoveryGuard = object : RecoveryGuard {
            override fun arm() {}
            override fun disarm() {}
        }
    }
}

/** Shared by sessions and set-up so only one of them touches USB debugging at a time. */
object PrivilegeLock {
    val mutex = Mutex()
}

/**
 * Switches USB debugging on, connects to the local adbd, launches the helper, runs the caller's
 * block, and switches USB debugging off again on every path. It only switches off what it
 * switched on (adbd already listening means someone else owns it).
 */
class PrivilegedSession(
    private val switches: DebugSwitches,
    private val adb: LocalAdb,
    private val store: PrivilegeStateStore,
    private val hotspot: Hotspot,
    /** Runs the adb work detached, so a blocking adb call cannot hold up the switch-off. */
    private val workScope: CoroutineScope,
    private val guard: RecoveryGuard = RecoveryGuard.None,
    private val now: () -> Long = System::currentTimeMillis,
) : HotspotSessions {

    /**
     * What the detached job hands back; the job itself never writes session state. [gotPort] is
     * false only when adbd was switched on and never opened the port.
     */
    private class JobResult<T>(val result: SessionResult<T>, val gotPort: Boolean = true)

    /**
     * Waits at most [LOCK_WAIT_MS] for set-up or another session to finish; a trigger runs inside
     * a broadcast window, and outlasting it gets the process killed. Busy touches nothing.
     */
    override suspend fun <T> run(block: suspend (Hotspot) -> T): SessionResult<T> {
        withTimeoutOrNull(LOCK_WAIT_MS) { PrivilegeLock.mutex.lock() } ?: return SessionResult.Failed(BUSY)
        try {
            return runLocked(block)
        } finally {
            PrivilegeLock.mutex.unlock()
        }
    }

    private suspend fun <T> runLocked(block: suspend (Hotspot) -> T): SessionResult<T> {
        if (!switches.hasPermission()) return SessionResult.NeedsPairing
        val initial = store.current()
        if (!ReadinessPolicy.isPrimed(initial, switches.bootCount())) return SessionResult.NotPrimed
        // A stale in-progress record means an earlier session of ours switched it on and died, so
        // an open port is ours to switch off; the port is then not probed at all.
        val portFoundOpen = initial.sessionInProgress || adb.portOpen()
        // A blocked app reads the owner's listening adbd as closed. Claiming it would switch the
        // owner's debugging off in clean-up, so a block found here touches nothing at all. (With a
        // stale record the session goes on as owned: its off-write is a local settings write.)
        if (!portFoundOpen && loopbackBlocked()) return SessionResult.Failed(BLOCKED)
        var owned = false
        val launched = AtomicBoolean(false)
        var job: Deferred<JobResult<T>>? = null
        try {
            owned = initial.sessionInProgress || !portFoundOpen
            if (owned) {
                store.update { it.copy(sessionInProgress = true) }
                // Before the on-write: if the process dies from here on, the guard's work recovers.
                runCatching { guard.arm() }
                if (!switches.setUsbDebugging(true)) return SessionResult.Failed(USB_ON_FAILED)
            }
            val started = workScope.async { work(owned, launched, block) }
            job = started
            // Blocking adb calls ignore cancellation, so the job is abandoned, not awaited.
            val outcome = withTimeoutOrNull(SESSION_DEADLINE_MS) { started.await() }
            if (outcome == null) {
                started.cancel()
                return SessionResult.Failed(TIMED_OUT)
            }
            return record(initial, outcome)
        } finally {
            job?.cancel()
            withContext(NonCancellable) { cleanUp(owned, launched.get()) }
        }
    }

    /** Persists what the session learned and returns the caller's result. */
    private suspend fun <T> record(initial: PrivilegeState, outcome: JobResult<T>): SessionResult<T> {
        val couldNotConnect = !outcome.gotPort || outcome.result == SessionResult.Failed(ADB_UNREACHABLE)
        // A block that began during the session: a missed port or failed connect then says nothing
        // about adbd or set-up, so it is reported as blocked, counts no miss and never un-primes.
        // Decided by re-probing the loopback, not by the exemption flag (which does not mean
        // blocked right now); if it cannot tell, the ordinary rules apply.
        if (couldNotConnect && loopbackBlocked()) return SessionResult.Failed(BLOCKED)
        if (!outcome.gotPort) {
            // A slow adbd start can miss the budget once; only a second miss in a row un-primes.
            val unprime = initial.portMisses + 1 >= PORT_MISSES_TO_UNPRIME
            store.update {
                if (unprime) it.copy(primedBootCount = null, portMisses = 0)
                else it.copy(portMisses = it.portMisses + 1)
            }
            return if (unprime) SessionResult.NotPrimed else SessionResult.Failed(PORT_DID_NOT_OPEN)
        }
        val result = outcome.result
        when {
            result is SessionResult.Done ->
                store.update { it.copy(lastSessionAtMs = now(), pairingLost = false, portMisses = 0) }
            result is SessionResult.NeedsPairing ->
                store.update { it.copy(pairingLost = true, portMisses = 0) }
            initial.portMisses != 0 -> store.update { it.copy(portMisses = 0) }
        }
        return result
    }

    private suspend fun <T> work(
        owned: Boolean,
        launched: AtomicBoolean,
        block: suspend (Hotspot) -> T,
    ): JobResult<T> {
        try {
            if (owned && !adb.awaitPort(open = true, PORT_UP_BUDGET_MS)) {
                return JobResult(SessionResult.NotPrimed, gotPort = false)
            }
            when (val launch = adb.connectAndLaunchHelper()) {
                LaunchResult.Unauthorised -> return JobResult(SessionResult.NeedsPairing)
                // The library's message can carry addresses; callers get a fixed reason.
                is LaunchResult.Failed -> return JobResult(SessionResult.Failed(ADB_UNREACHABLE))
                LaunchResult.Ok -> launched.set(true)
            }
            // A blocking launch can return after the caller gave up; the block must not start then.
            currentCoroutineContext().ensureActive()
            return JobResult(SessionResult.Done(block(hotspot)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return JobResult(SessionResult.Failed(e.message ?: e.toString()))
        }
    }

    /** False when the probe itself fails: it cannot tell, so the ordinary rules apply. */
    private suspend fun loopbackBlocked(): Boolean = try {
        adb.loopbackBlocked()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    /** Crash recovery. Returns true when it had to switch USB debugging off. */
    suspend fun recoverIfInterrupted(): Boolean = PrivilegeLock.mutex.withLock {
        if (!store.current().sessionInProgress) return@withLock false
        val off = switches.setUsbDebugging(false)
        // As in clean-up: a session queued behind recovery must not mistake the still-closing
        // adbd for the owner's own debugging.
        // A cancelled wait must end recovery here, leaving the record for a later retry.
        try {
            adb.awaitPort(open = false, PORT_DOWN_BUDGET_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        }
        if (off) store.update { it.copy(sessionInProgress = false) }
        true
    }

    /**
     * Each step is isolated so one failure cannot skip the switch-off. The adb steps can block
     * without honouring cancellation, so they run detached and are given up on after a deadline;
     * the settings write is local and always reached.
     */
    private suspend fun cleanUp(owned: Boolean, launched: Boolean) {
        // The helper outlives the session when the owner's own debugging keeps adbd up.
        if (launched) bounded(STOP_HELPER_DEADLINE_MS) { adb.stopHelper() }
        bounded(DISCONNECT_DEADLINE_MS) { adb.disconnect() }
        if (!owned) return
        // Keep the in-progress record if the switch-off failed, so recovery retries it.
        val off = runCatching { switches.setUsbDebugging(false) }.getOrDefault(false)
        runCatching { adb.awaitPort(open = false, PORT_DOWN_BUDGET_MS) }
        if (off) {
            runCatching { store.update { it.copy(sessionInProgress = false) } }
            // Left armed when the switch-off failed, so the guard's work retries the recovery.
            runCatching { guard.disarm() }
        }
    }

    private suspend fun bounded(deadlineMs: Long, step: suspend () -> Unit) {
        val j = workScope.async { runCatching { step() } }
        withTimeoutOrNull(deadlineMs) { j.await() }
        j.cancel()
    }

    companion object {
        /** A trigger runs inside a broadcast window, so it never waits long for set-up. */
        const val LOCK_WAIT_MS = 8_000L
        const val BUSY = "busy"
        const val TIMED_OUT = "timed out"
        const val USB_ON_FAILED = "could not switch USB debugging on"
        const val ADB_UNREACHABLE = "could not reach adb"
        const val PORT_DID_NOT_OPEN = "debugging port did not open"
        /** Android's background network restrictions blocked the app's loopback connections. */
        const val BLOCKED = "blocked by battery optimisation"
        const val PORT_MISSES_TO_UNPRIME = 2
        const val PORT_UP_BUDGET_MS = 3_000L
        const val PORT_DOWN_BUDGET_MS = 2_000L
        const val SESSION_DEADLINE_MS = 30_000L
        const val STOP_HELPER_DEADLINE_MS = 4_000L
        const val DISCONNECT_DEADLINE_MS = 5_000L

        /** [guard] defaults to the WorkManager recovery deadline. */
        fun create(
            context: Context,
            guard: RecoveryGuard = SetupScheduler.recoveryGuard(context, SetupScheduler.SESSION_RECOVERY),
        ): PrivilegedSession = PrivilegedSession(
            SystemDebugSwitches(context),
            LibadbLocalAdb(context),
            DataStorePrivilegeStateStore(context),
            HotspotDaemonClient(context),
            CoroutineScope(SupervisorJob() + Dispatchers.IO),
            guard,
        )
    }
}
