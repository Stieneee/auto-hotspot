package com.stieneee.autohotspot.privilege

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Stages the shell-UID daemon dex to /data/local/tmp over an ADB shell connection and
 * launches it under the shell UID via `app_process`, then probes its abstract socket.
 */
class DaemonLauncher(private val context: Context) {

    private val appContext = context.applicationContext

    /** True once the daemon's abstract LocalSocket is accepting connections. */
    suspend fun isDaemonRunning(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            LocalSocket().use {
                it.connect(
                    LocalSocketAddress(SOCKET_NAME, LocalSocketAddress.Namespace.ABSTRACT)
                )
            }
            true
        }.getOrDefault(false)
    }

    /**
     * Push the daemon dex and launch it. [host]/[port] address a wireless-debugging
     * *connect* endpoint (localhost).
     *
     * The daemon (Task 8) enforces UID auth: it reads an allowed app UID from args[0] and
     * rejects abstract-socket peers whose UID differs. We therefore pass THIS app's uid as
     * the first program argument after the class name — omitting it would leave the daemon
     * unrestricted.
     */
    suspend fun arm(host: String, port: Int): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            // 1. Stage the dex where the shell UID can read it. ~7KB dex -> ~9.5KB base64,
            //    well under MAX_ARG_STRLEN (128KB), so a single-line `base64 -d` is safe.
            val dexBytes = appContext.assets.open(DEX_ASSET).readBytes()
            val b64 = Base64.encodeToString(dexBytes, Base64.NO_WRAP)
            AdbManager.shell(
                appContext, host, port,
                listOf("echo $b64 | base64 -d > $DEX_PATH")
            ).getOrThrow()

            // 2. Launch detached under the shell UID, passing the app uid as the auth arg.
            val appUid = appContext.applicationInfo.uid
            AdbManager.shell(
                appContext, host, port,
                listOf(
                    "CLASSPATH=$DEX_PATH nohup app_process /system/bin " +
                        "$DAEMON_MAIN $appUid >/dev/null 2>&1 &"
                )
            ).getOrThrow()
            Unit
        }
    }

    companion object {
        private const val SOCKET_NAME = "auto_hotspot_daemon"
        private const val DEX_ASSET = "hotspot-daemon.dex"
        private const val DEX_PATH = "/data/local/tmp/hotspot-daemon.dex"
        private const val DAEMON_MAIN = "com.stieneee.autohotspot.daemon.DaemonMain"
    }
}
