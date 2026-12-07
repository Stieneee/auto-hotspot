package com.stieneee.autohotspot.privilege

import com.stieneee.autohotspot.core.HotspotState
import com.stieneee.autohotspot.core.PrivilegeState
import com.stieneee.autohotspot.core.SoftApConfig
import com.stieneee.autohotspot.data.PrivilegeStateStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

internal class FakeSwitches : DebugSwitches {
    var permission = true
    var boot = 1
    val usbWrites = mutableListOf<Boolean>()
    var onUsbWrite: (Boolean) -> Unit = {}
    var onWriteResult = true
    var offWriteResult = true

    /** Current Wireless debugging value, as the owner or an accepted write left it. */
    var wireless = false
    val wirelessWrites = mutableListOf<Boolean>()
    /** Ordered record of Wireless writes and rollback steps, shared with [FakeSetupAdb]. */
    var log = mutableListOf<String>()
    /** False models Android's authorisation dialog: a write of "on" bounces back to off. */
    var wirelessHolds = true
    /** With [wirelessHolds] false, the owner answers the dialog this long after the write. */
    var wirelessComesOnAfterMs: Long? = null
    var clock: () -> Long = { 0L }
    private var bouncedAt: Long? = null
    /** False models an app that is not on the battery-optimisation allowlist. */
    var background = true

    override fun hasPermission() = permission
    override fun backgroundAllowed() = background
    override fun setUsbDebugging(on: Boolean): Boolean {
        onUsbWrite(on)
        usbWrites += on
        return if (on) onWriteResult else offWriteResult
    }
    /** Runs inside a Wireless write before it is recorded; a test may block here to model a slow write. */
    var beforeWirelessWrite: (Boolean) -> Unit = {}
    /** False models a missing permission: the off-write is refused and Wireless debugging stays as it was. */
    var wirelessOffWriteResult = true
    /** True models the real secure-settings write: refused (and nothing changes) without the permission. */
    var writesNeedPermission = false
    override fun setWirelessDebugging(on: Boolean): Boolean {
        beforeWirelessWrite(on)
        wirelessWrites += on
        log += "wireless:$on"
        if (!on && !wirelessOffWriteResult) return false
        if (writesNeedPermission && !permission) return false
        if (!on) {
            wireless = false
            bouncedAt = null
        } else if (wirelessHolds) {
            wireless = true
        } else {
            bouncedAt = clock()
        }
        return true
    }
    override fun wirelessDebuggingOn(): Boolean {
        val at = bouncedAt
        val after = wirelessComesOnAfterMs
        if (at != null && after != null && clock() - at >= after) wireless = true
        return wireless
    }
    override fun bootCount() = boot
}

internal class FakeAdb : LocalAdb {
    var open = false
    var opensAfterEnable = true
    var launch: LaunchResult = LaunchResult.Ok
    var disconnects = 0
    val calls = mutableListOf<String>()
    var stopHelperThrows = false
    val awaitOpenCalls = mutableListOf<Long>()
    val awaitClosedCalls = mutableListOf<Pair<Boolean, Long>>()
    /** True models Android's background network block: the app's own loopback connects fail. */
    var blocked = false
    var blockedChecks = 0
    /** Runs when a test's session waits for the port to open, e.g. to start a block mid-session. */
    var onAwaitOpen: () -> Unit = {}
    override suspend fun portOpen() = open
    override suspend fun loopbackBlocked(): Boolean { blockedChecks++; return blocked }
    override suspend fun awaitPort(open: Boolean, budgetMs: Long): Boolean {
        if (open) {
            onAwaitOpen()
            awaitOpenCalls += budgetMs
            if (opensAfterEnable) this.open = true
        } else {
            awaitClosedCalls += false to budgetMs
            this.open = false
        }
        return this.open == open
    }
    /** Hooks that let a test stall a call (awaitCancellation) or take virtual time. */
    var onLaunch: suspend () -> Unit = {}
    var onStopHelper: suspend () -> Unit = {}
    var onDisconnect: suspend () -> Unit = {}
    override suspend fun connectAndLaunchHelper(): LaunchResult { onLaunch(); return launch }
    override suspend fun disconnect() { disconnects++; calls += "disconnect"; onDisconnect() }
    override suspend fun stopHelper() {
        calls += "stopHelper"
        onStopHelper()
        if (stopHelperThrows) error("stop failed")
    }
}

internal class FakeStore(var state: PrivilegeState) : PrivilegeStateStore {
    val history = mutableListOf<PrivilegeState>()
    override suspend fun current() = state
    override suspend fun update(transform: (PrivilegeState) -> PrivilegeState) {
        state = transform(state)
        history += state
    }
}

internal class FakeGuard : RecoveryGuard {
    var armed = false
    val calls = mutableListOf<String>()
    var throws = false
    override fun arm() {
        calls += "arm"
        if (throws) error("WorkManager unavailable")
        armed = true
    }
    override fun disarm() {
        calls += "disarm"
        if (throws) error("WorkManager unavailable")
        armed = false
    }
}

internal class FakeHotspot : Hotspot {
    override suspend fun on(cfg: SoftApConfig) = HotspotResult.Ok
    override suspend fun off() = HotspotResult.Ok
    override suspend fun status() = HotspotState.OFF
}

internal class FakeProbe : NetworkProbe {
    var wifi = true
    var fp: String? = "home"
    override fun onWifi() = wifi
    override fun fingerprint() = fp
}

internal class FakeSetupAdb : SetupAdb {
    var tls: TlsResult = TlsResult.Ok
    var grantWorks = true
    var tlsCalls = 0
    var grantCalls = 0
    var disconnectCalls = 0
    var dropTcpModeCalls = 0
    var dropTcpModeThrows = false
    /** Hooks that let a test make a call stall or take virtual time. */
    var onConnectTls: suspend () -> Unit = {}
    var onDropTcpMode: suspend () -> Unit = {}
    var onDisconnect: suspend () -> Unit = {}
    var onEnableListenerSent: suspend () -> Unit = {}
    var log = mutableListOf<String>()
    /** When set, a working grant flips this fake's permission on, like the real grant would. */
    var grantSetsPermissionOn: FakeSwitches? = null
    override suspend fun connectTls(timeoutMs: Long): TlsResult { tlsCalls++; onConnectTls(); return tls }
    override suspend fun grantPrivileges(): Boolean {
        grantCalls++
        if (grantWorks) grantSetsPermissionOn?.permission = true
        return grantWorks
    }
    /** Runs inside the listener call, before [SetupAdb.enableListener]'s mayRequest; cancellation does not stop it. */
    var onBeforeRequest: suspend () -> Unit = {}
    /** What each mayRequest call answered, and how many TCP-mode requests were actually sent. */
    val mayRequestAnswers = mutableListOf<Boolean>()
    var requestsSent = 0
    override suspend fun enableListener(mayRequest: () -> Boolean): Boolean {
        // Models the real adb calls, which are blocking: once started, cancellation does not stop them.
        val sent = withContext(NonCancellable) {
            onBeforeRequest()
            val allowed = mayRequest()
            mayRequestAnswers += allowed
            if (allowed) requestsSent++
            allowed
        }
        if (!sent) return false
        onEnableListenerSent()
        return true
    }
    override suspend fun dropTcpMode() {
        dropTcpModeCalls++
        log += "dropTcpMode"
        onDropTcpMode()
        if (dropTcpModeThrows) error("rollback failed")
    }
    override suspend fun disconnect() { disconnectCalls++; log += "disconnect"; onDisconnect() }
}
