package com.stieneee.autohotspot.privilege

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.InetSocketAddress
import java.net.Socket

sealed interface TlsResult {
    data object Ok : TlsResult
    data object PairingRequired : TlsResult
    data class Unreachable(val msg: String) : TlsResult
}

/** True only when the property reads back exactly as the loopback-only listener address. */
internal fun listenerPropertyApplied(getpropOutput: String): Boolean =
    getpropOutput.trim() == "tcp:localhost:5555"

/** The adb-over-TLS steps of set-up, which need Wireless debugging on. */
interface SetupAdb {
    suspend fun connectTls(timeoutMs: Long): TlsResult
    suspend fun grantPermission(): Boolean
    suspend fun enableListener(): Boolean
    /** Plain TCP connect to host:5555 with a 500 ms timeout. */
    suspend fun portReachableOn(host: String): Boolean
    /** Best-effort adb `usb:` request: adbd leaves TCP mode. */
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

    // The coordinator's hasPermission() re-check decides whether the grant worked.
    override suspend fun grantPermission(): Boolean =
        AdbManager.autoShell(
            appContext,
            listOf("pm", "grant", appContext.packageName, "android.permission.WRITE_SECURE_SETTINGS"),
        ).isSuccess

    // UNVERIFIED on the phone until plan Task 1 runs; if that check fails this function changes.
    override suspend fun enableListener(): Boolean {
        val set = AdbManager.autoShell(
            appContext,
            listOf("setprop", "service.adb.listen_addrs", "tcp:localhost:5555"),
        )
        if (set.isFailure) return false
        // A refused setprop still looks like a successful shell call; tcpip:5555 without the
        // property would open plain TCP on every interface. Fail closed.
        val applied = AdbManager.autoShell(appContext, listOf("getprop", "service.adb.listen_addrs"))
            .getOrNull()
        if (applied == null || !listenerPropertyApplied(applied)) return false
        // adbd restarts itself on this request, which ends the stream with an IOException
        // ("Stream closed"). That is expected; the coordinator's port check is the real judge.
        sendRestartRequest("tcpip:5555")
        return true
    }

    override suspend fun portReachableOn(host: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { it.connect(InetSocketAddress(host, LocalAdb.ADB_PORT), 500) }
            true
        }.getOrDefault(false)
    }

    override suspend fun dropTcpMode() {
        sendRestartRequest("usb:")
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
