package com.stieneee.autohotspot.privilege

import android.content.Context
import io.github.muntashirakon.adb.AdbAuthenticationFailedException
import io.github.muntashirakon.adb.AdbPairingRequiredException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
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
    /**
     * True when the app's own loopback connections are blocked (Android's background network
     * restrictions): a connect to a server socket of the app's own on 127.0.0.1 fails. False when
     * they work, or when it cannot tell.
     */
    suspend fun loopbackBlocked(): Boolean
    /** Polls every 100 ms until the port is in the wanted state or the budget runs out. */
    suspend fun awaitPort(open: Boolean, budgetMs: Long): Boolean
    suspend fun connectAndLaunchHelper(): LaunchResult
    suspend fun disconnect()
    /** Best-effort: asks the helper launched for this session to exit. Never throws on failure. */
    suspend fun stopHelper()

    companion object {
        const val ADB_PORT = 5555
    }
}

/**
 * Reuses a helper that already answers with the current token, otherwise rotates the token and
 * launches a new one.
 *
 * A token only ever reaches the adb peer that launched the helper holding it. A fake peer on the
 * port cannot start a shell-uid helper, so a helper answering with the current token was launched
 * through the real adbd and that token was never shown to anyone else. A fresh token is used for
 * every launch, so a fake peer that captured one learns nothing that works later. Reuse also
 * covers a helper left over from a session where the owner's own debugging kept adbd up, which
 * would otherwise hold the helper port against the new launch.
 */
internal suspend fun launchOrReuseHelper(
    helperAnswers: suspend () -> Boolean,
    rotateToken: () -> Unit,
    launch: suspend () -> Result<Unit>,
): LaunchResult {
    if (helperAnswers()) return LaunchResult.Ok
    rotateToken()
    return launch().fold(
        onSuccess = { LaunchResult.Ok },
        onFailure = { LaunchResult.Failed(it.message ?: it.toString()) },
    )
}

class LibadbLocalAdb(context: Context) : LocalAdb {
    private val appContext = context.applicationContext

    override suspend fun portOpen(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            Socket().use { it.connect(InetSocketAddress(HOST, LocalAdb.ADB_PORT), 300) }
            true
        }.getOrDefault(false)
    }

    /**
     * A self-test needing no knowledge of error codes: listen on 127.0.0.1 in this process and
     * connect to it. If even that fails, the app's loopback connects are being blocked.
     */
    override suspend fun loopbackBlocked(): Boolean = withContext(Dispatchers.IO) {
        val server = try {
            ServerSocket(0, 1, InetAddress.getByName(HOST))
        } catch (_: Exception) {
            return@withContext false // Cannot tell; callers fall back to their ordinary rules.
        }
        server.use { s ->
            try {
                Socket().use { it.connect(InetSocketAddress(s.inetAddress, s.localPort), SELF_TEST_TIMEOUT_MS) }
                false
            } catch (_: Exception) {
                true
            }
        }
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
        val launcher = DaemonLauncher(appContext)
        launchOrReuseHelper(
            helperAnswers = { launcher.isDaemonRunning() },
            rotateToken = { DaemonToken.rotate(appContext) },
            launch = { launcher.arm(HOST, LocalAdb.ADB_PORT) },
        )
    }

    override suspend fun stopHelper() {
        HotspotDaemonClient(appContext).shutdown()
    }

    override suspend fun disconnect() {
        withContext(Dispatchers.IO) {
            runCatching { AutoHotspotAdbManager.get(appContext).disconnect() }
        }
    }

    private companion object {
        const val HOST = "127.0.0.1"
        const val POLL_MS = 100L
        const val SELF_TEST_TIMEOUT_MS = 500
    }
}
