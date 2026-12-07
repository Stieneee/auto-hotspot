package com.stieneee.autohotspot.privilege

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

sealed interface TlsResult {
    data object Ok : TlsResult
    data object PairingRequired : TlsResult
    data class Unreachable(val msg: String) : TlsResult
}

/**
 * Puts [packageName] on the battery-optimisation allowlist, which the shell user may do. Without
 * it Android's background network restrictions block the app's loopback connections to adb and
 * the helper. Used by set-up and before every helper launch.
 */
internal fun backgroundAllowlistCommand(packageName: String): String =
    "dumpsys deviceidle whitelist +$packageName"

/** The adb-over-TLS steps of set-up, which need Wireless debugging on. */
interface SetupAdb {
    suspend fun connectTls(timeoutMs: Long): TlsResult
    /**
     * Grants WRITE_SECURE_SETTINGS and puts the app on the battery-optimisation allowlist, both
     * over the set-up's adb connection. Each is attempted whatever the other's result; true when
     * both commands ran.
     */
    suspend fun grantPrivileges(): Boolean
    /**
     * Puts adbd in plain TCP mode on port 5555. [mayRequest] is called once, immediately before
     * the TCP-mode request would be sent, and nowhere else; the request is sent only if it returns
     * true. Returns true when the request was sent, false when [mayRequest] said no.
     */
    suspend fun enableListener(mayRequest: () -> Boolean): Boolean
    /** Best-effort rollback of [enableListener]: adbd back to USB mode. Never throws. */
    suspend fun dropTcpMode()
    suspend fun disconnect()
}

class LibadbSetupAdb(context: Context) : SetupAdb {
    private val appContext = context.applicationContext

    override suspend fun connectTls(timeoutMs: Long): TlsResult =
        AdbManager.autoConnect(appContext, timeoutMs).fold(
            onSuccess = { TlsResult.Ok },
            onFailure = {
                val msg = it.message ?: it.toString()
                if (msg.contains(AdbManager.PAIRING_REQUIRED)) TlsResult.PairingRequired
                else TlsResult.Unreachable(msg)
            },
        )

    // The coordinator's hasPermission() re-check decides whether the grant worked; the
    // exemption is best-effort and set-up does not depend on it.
    override suspend fun grantPrivileges(): Boolean {
        val permission = AdbManager.autoShell(
            appContext,
            listOf("pm", "grant", appContext.packageName, "android.permission.WRITE_SECURE_SETTINGS"),
        ).isSuccess
        val exemption = AdbManager.autoShell(
            appContext,
            listOf(backgroundAllowlistCommand(appContext.packageName)),
        ).isSuccess
        return permission && exemption
    }

    /*
     * Plain TCP mode, by the owner's decision. A loopback-only listener
     * (`setprop service.adb.listen_addrs tcp:localhost:5555`) is denied to the shell user on
     * Android 17 (see the spec's "Verification 0 result"), and the owner approved plain TCP mode on
     * 2026-11-29. The port is therefore reachable on every interface while adbd runs; the adb key
     * check is what protects it.
     */
    override suspend fun enableListener(mayRequest: () -> Boolean): Boolean {
        // The coordinator may have stopped waiting for us; then it must never be sent.
        if (!mayRequest()) return false
        // adbd restarts itself on this request, which ends the stream with an IOException
        // ("Stream closed"). That is expected; the coordinator's port check is the real judge.
        sendRestartRequest("tcpip:5555")
        return true
    }

    /** Reconnects (adbd closed the old connection when it restarted into TCP mode) and sends `usb:`. */
    override suspend fun dropTcpMode() {
        runCatching {
            withContext(Dispatchers.IO) { runCatching { AutoHotspotAdbManager.get(appContext).disconnect() } }
            // adbd closed the old connection when it restarted into TCP mode.
            AdbManager.autoConnect(appContext, 5_000)
            sendRestartRequest("usb:")
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
    }

    /** Opens the adb service and reads it to its end, bounded; timeout, error and end all count as sent. */
    private suspend fun sendRestartRequest(service: String) {
        withTimeoutOrNull(REQUEST_TIMEOUT_MS) {
            runInterruptible(Dispatchers.IO) {
                runCatching {
                    AutoHotspotAdbManager.get(appContext).openStream(service).use { s ->
                        s.openInputStream().bufferedReader().readText()
                    }
                }
            }
        }
    }

    override suspend fun disconnect() {
        withContext(Dispatchers.IO) {
            runCatching { AutoHotspotAdbManager.get(appContext).disconnect() }
        }
    }

    private companion object {
        const val REQUEST_TIMEOUT_MS = 3_000L
    }
}
