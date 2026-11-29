package com.stieneee.autohotspot.privilege

import android.content.Context
import com.stieneee.autohotspot.core.ReadinessPolicy
import com.stieneee.autohotspot.data.DataStorePrivilegeStateStore
import com.stieneee.autohotspot.data.PrivilegeStateStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface SessionResult<out T> {
    data class Done<T>(val value: T) : SessionResult<T>
    data object NotPrimed : SessionResult<Nothing>
    data object NeedsPairing : SessionResult<Nothing>
    data class Failed(val msg: String) : SessionResult<Nothing>
}

interface HotspotSessions {
    suspend fun <T> run(block: suspend (Hotspot) -> T): SessionResult<T>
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
    private val now: () -> Long = System::currentTimeMillis,
) : HotspotSessions {

    override suspend fun <T> run(block: suspend (Hotspot) -> T): SessionResult<T> =
        PrivilegeLock.mutex.withLock {
            if (!switches.hasPermission()) return@withLock SessionResult.NeedsPairing
            val initial = store.current()
            if (!ReadinessPolicy.isPrimed(initial, switches.bootCount())) {
                return@withLock SessionResult.NotPrimed
            }
            var owned = false
            var launched = false
            try {
                // A stale in-progress record means an earlier session of ours switched it on and
                // died, so an open port is ours to switch off.
                owned = initial.sessionInProgress || !adb.portOpen()
                if (owned) {
                    store.update { it.copy(sessionInProgress = true) }
                    if (!switches.setUsbDebugging(true)) {
                        return@withLock SessionResult.Failed("could not switch USB debugging on")
                    }
                    if (!adb.awaitPort(open = true, PORT_UP_BUDGET_MS)) {
                        store.update { it.copy(primedBootCount = null) }
                        return@withLock SessionResult.NotPrimed
                    }
                }
                when (val launch = adb.connectAndLaunchHelper()) {
                    LaunchResult.Unauthorised -> return@withLock SessionResult.NeedsPairing
                    is LaunchResult.Failed -> return@withLock SessionResult.Failed(launch.msg)
                    LaunchResult.Ok -> launched = true
                }
                val value = try {
                    block(hotspot)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    return@withLock SessionResult.Failed(e.message ?: e.toString())
                }
                store.update { it.copy(lastSessionAtMs = now()) }
                SessionResult.Done(value)
            } finally {
                withContext(NonCancellable) { cleanUp(owned, launched) }
            }
        }

    /** Crash recovery. Returns true when it had to switch USB debugging off. */
    suspend fun recoverIfInterrupted(): Boolean = PrivilegeLock.mutex.withLock {
        if (!store.current().sessionInProgress) return@withLock false
        val off = switches.setUsbDebugging(false)
        if (off) store.update { it.copy(sessionInProgress = false) }
        true
    }

    /** Each step is isolated so one failure cannot skip the switch-off. */
    private suspend fun cleanUp(owned: Boolean, launched: Boolean) {
        // The helper outlives the session when the owner's own debugging keeps adbd up.
        if (launched) runCatching { adb.stopHelper() }
        runCatching { adb.disconnect() }
        if (!owned) return
        // Keep the in-progress record if the switch-off failed, so recovery retries it.
        val off = runCatching { switches.setUsbDebugging(false) }.getOrDefault(false)
        runCatching { adb.awaitPort(open = false, PORT_DOWN_BUDGET_MS) }
        if (off) runCatching { store.update { it.copy(sessionInProgress = false) } }
    }

    companion object {
        const val PORT_UP_BUDGET_MS = 3_000L
        const val PORT_DOWN_BUDGET_MS = 2_000L

        fun create(context: Context): PrivilegedSession = PrivilegedSession(
            SystemDebugSwitches(context),
            LibadbLocalAdb(context),
            DataStorePrivilegeStateStore(context),
            HotspotDaemonClient(context),
        )
    }
}
