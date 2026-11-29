package com.stieneee.autohotspot.privilege

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

sealed interface TlsResult {
    data object Ok : TlsResult
    data object PairingRequired : TlsResult
    data class Unreachable(val msg: String) : TlsResult
}

/** True only when the property reads back exactly as the loopback-only listener address. */
internal fun listenerPropertyApplied(getpropOutput: String): Boolean =
    getpropOutput.trim() == "tcp:localhost:5555"

internal enum class ProbeResult { EXPOSED, SAFE, UNVERIFIABLE }

/** A connect that succeeded is exposed; only an outright refusal is safe; anything else is unknown. */
internal fun classifyProbe(failure: Throwable?): ProbeResult = when (failure) {
    null -> ProbeResult.EXPOSED
    is ConnectException -> ProbeResult.SAFE
    else -> ProbeResult.UNVERIFIABLE
}

/** Silence is not safety: no results at all, or any unverifiable one, counts as exposed. */
internal fun listenerExposed(results: List<ProbeResult>): Boolean =
    results.isEmpty() || results.any { it != ProbeResult.SAFE }

/** Every local address that is not loopback or the any-local address. */
internal fun addressesToProbe(all: List<InetAddress>): List<InetAddress> =
    all.filter { !it.isLoopbackAddress && !it.isAnyLocalAddress }

/** The adb-over-TLS steps of set-up, which need Wireless debugging on. */
interface SetupAdb {
    suspend fun connectTls(timeoutMs: Long): TlsResult
    suspend fun grantPermission(): Boolean
    /**
     * Asks adbd to listen on loopback port 5555. [mayRequest] is called once, immediately before
     * the TCP-mode request would be sent, and nowhere else; the request is sent only if it returns
     * true. When it returns false nothing is sent and this returns false.
     */
    suspend fun enableListener(mayRequest: () -> Boolean): Boolean
    /**
     * True when port 5555 accepts a connection on any local non-loopback address, or when that
     * cannot be verified. False means nothing but the phone itself can reach the listener.
     */
    suspend fun listenerReachableOffLoopback(): Boolean
    /**
     * Best-effort rollback of [enableListener]: adbd back to USB mode. The listener property is
     * deliberately left as it is (see the implementation). Never throws.
     */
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
    override suspend fun enableListener(mayRequest: () -> Boolean): Boolean {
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
        // The coordinator may have stopped waiting for us; then it must never be sent.
        if (!mayRequest()) return false
        sendRestartRequest("tcpip:5555")
        return true
    }

    override suspend fun listenerReachableOffLoopback(): Boolean = withContext(Dispatchers.IO) {
        val addresses = try {
            val all = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                .filter { it.isUp }
                .flatMap { it.inetAddresses.toList() }
            addressesToProbe(all)
        } catch (e: Exception) {
            return@withContext true
        }
        listenerExposed(
            addresses.map { address ->
                val failure = runCatching {
                    Socket().use { it.connect(InetSocketAddress(address, LocalAdb.ADB_PORT), 300) }
                }.exceptionOrNull()
                classifyProbe(failure)
            },
        )
    }

    /**
     * Leaves `service.adb.listen_addrs` alone on purpose: a loopback restriction left in place is
     * harmless, while one removed before `usb:` is confirmed would leave adbd on every interface.
     */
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
