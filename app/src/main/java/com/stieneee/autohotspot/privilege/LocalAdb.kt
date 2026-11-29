package com.stieneee.autohotspot.privilege

import android.content.Context
import io.github.muntashirakon.adb.AdbAuthenticationFailedException
import io.github.muntashirakon.adb.AdbPairingRequiredException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit

sealed interface LaunchResult {
    data object Ok : LaunchResult
    data object Unauthorised : LaunchResult
    data class Failed(val msg: String) : LaunchResult
}

interface LocalAdb {
    /** 127.0.0.1:5555 accepts a connection (300 ms connect timeout). */
    suspend fun portOpen(): Boolean
    /** Polls every 100 ms until the port is in the wanted state or the budget runs out. */
    suspend fun awaitPort(open: Boolean, budgetMs: Long): Boolean
    suspend fun connectAndLaunchHelper(): LaunchResult
    suspend fun disconnect()

    companion object {
        const val ADB_PORT = 5555
    }
}

class LibadbLocalAdb(context: Context) : LocalAdb {
    private val appContext = context.applicationContext

    override suspend fun portOpen(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { it.connect(InetSocketAddress(HOST, LocalAdb.ADB_PORT), 300) }
            true
        }.getOrDefault(false)
    }

    override suspend fun awaitPort(open: Boolean, budgetMs: Long): Boolean {
        var waited = 0L
        while (true) {
            if (portOpen() == open) return true
            if (waited >= budgetMs) return false
            delay(POLL_MS)
            waited += POLL_MS
        }
    }

    override suspend fun connectAndLaunchHelper(): LaunchResult = withContext(Dispatchers.IO) {
        val mgr = AutoHotspotAdbManager.get(appContext)
        try {
            runCatching { mgr.disconnect() }
            mgr.setThrowOnUnauthorised(true)
            mgr.setTimeout(5, TimeUnit.SECONDS)
            if (!mgr.connect(HOST, LocalAdb.ADB_PORT)) {
                return@withContext LaunchResult.Failed("adb connect returned false")
            }
        } catch (e: AdbPairingRequiredException) {
            return@withContext LaunchResult.Unauthorised
        } catch (e: AdbAuthenticationFailedException) {
            return@withContext LaunchResult.Unauthorised
        } catch (e: Exception) {
            return@withContext LaunchResult.Failed(e.message ?: e.toString())
        }
        // Fresh token per launch: the launch command carries it, and the peer on the port
        // may not be a real adbd.
        DaemonToken.rotate(appContext)
        DaemonLauncher(appContext).arm(HOST, LocalAdb.ADB_PORT).fold(
            onSuccess = { LaunchResult.Ok },
            onFailure = { LaunchResult.Failed(it.message ?: it.toString()) },
        )
    }

    override suspend fun disconnect() {
        withContext(Dispatchers.IO) {
            runCatching { AutoHotspotAdbManager.get(appContext).disconnect() }
        }
    }

    private companion object {
        const val HOST = "127.0.0.1"
        const val POLL_MS = 100L
    }
}
