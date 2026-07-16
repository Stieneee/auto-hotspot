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
            // Route both the stage and launch commands over the host/port shell connection.
            AdbManager.shell(appContext, host, port, listOf(stageCommand())).getOrThrow()
            AdbManager.shell(appContext, host, port, listOf(launchCommand())).getOrThrow()
            Unit
        }
    }

    /**
     * Host/port-free counterpart to [arm]: stages the dex and launches the daemon over
     * [AdbManager.autoShell], which mDNS-discovers and (re)connects to adbd as needed. Reuses the
     * exact same staging + launch strings — including the app-uid auth arg — as [arm].
     */
    suspend fun armAuto(connectTimeoutMs: Long = 20_000): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            AdbManager.autoShell(appContext, listOf(stageCommand()), connectTimeoutMs).getOrThrow()
            AdbManager.autoShell(appContext, listOf(launchCommand()), connectTimeoutMs).getOrThrow()
            Unit
        }
    }

    /**
     * The dex asset never changes at runtime, so read + base64-encode it exactly once and reuse the
     * cached string for every [arm]/[armAuto] call. If the asset is missing this throws
     * (FileNotFoundException/IOException) — a genuine packaging bug, deliberately surfaced as-is so
     * it is not misclassified as an adbd-unreachable failure.
     */
    private val dexBase64: String by lazy {
        val dexBytes = appContext.assets.open(DEX_ASSET).readBytes()
        Base64.encodeToString(dexBytes, Base64.NO_WRAP)
    }

    /**
     * Shell line that stages the dex where the shell UID can read it. ~7KB dex -> ~9.5KB base64,
     * well under MAX_ARG_STRLEN (128KB), so a single-line `base64 -d` is safe.
     */
    private fun stageCommand(): String = "echo $dexBase64 | base64 -d > $DEX_PATH"

    /**
     * Shell line that launches the daemon detached under the shell UID, passing THIS app's uid as
     * the first program argument (args[0]) — the daemon enforces UID auth against it, so omitting
     * it would leave the daemon unrestricted.
     */
    private fun launchCommand(): String {
        val appUid = appContext.applicationInfo.uid
        // `setsid` fully detaches the daemon into its own session so it SURVIVES the ADB shell
        // stream closing. `nohup ... &` alone is not enough: when libadb closes the wireless
        // `shell:` stream, adbd kills the shell's process group and takes the daemon with it
        // (verified on-device — the daemon died the instant pairing/arm finished). Redirect stdin
        // from /dev/null too so nothing keeps the stream open.
        return "CLASSPATH=$DEX_PATH setsid app_process /system/bin " +
            "$DAEMON_MAIN $appUid </dev/null >/dev/null 2>&1 &"
    }

    companion object {
        private const val SOCKET_NAME = "auto_hotspot_daemon"
        private const val DEX_ASSET = "hotspot-daemon.dex"
        private const val DEX_PATH = "/data/local/tmp/hotspot-daemon.dex"
        private const val DAEMON_MAIN = "com.stieneee.autohotspot.daemon.DaemonMain"
    }
}
