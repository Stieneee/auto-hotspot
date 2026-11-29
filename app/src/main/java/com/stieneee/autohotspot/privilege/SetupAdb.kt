package com.stieneee.autohotspot.privilege

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

sealed interface TlsResult {
    data object Ok : TlsResult
    data object PairingRequired : TlsResult
    data class Unreachable(val msg: String) : TlsResult
}

/** The adb-over-TLS steps of set-up, which need Wireless debugging on. */
interface SetupAdb {
    suspend fun connectTls(timeoutMs: Long): TlsResult
    suspend fun grantPermission(): Boolean
    suspend fun enableListener(): Boolean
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

    override suspend fun grantPermission(): Boolean =
        AdbManager.autoShell(
            appContext,
            listOf("pm", "grant", appContext.packageName, "android.permission.WRITE_SECURE_SETTINGS"),
        ).isSuccess

    // UNVERIFIED on the phone until plan Task 1 runs; if that check fails this function changes.
    override suspend fun enableListener(): Boolean {
        val property = AdbManager.autoShell(
            appContext,
            listOf("setprop", "service.adb.listen_addrs", "tcp:localhost:5555"),
        )
        if (property.isFailure) return false
        // adbd restarts itself on this request, which ends the stream with an IOException
        // ("Stream closed"). That is expected; the coordinator's port check is the real judge.
        withContext(Dispatchers.IO) {
            runCatching {
                AutoHotspotAdbManager.get(appContext).openStream("tcpip:5555").use { s ->
                    s.openInputStream().bufferedReader().readText()
                }
            }
        }
        return true
    }

    override suspend fun disconnect() {
        withContext(Dispatchers.IO) {
            runCatching { AutoHotspotAdbManager.get(appContext).disconnect() }
        }
    }
}
