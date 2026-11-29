package com.stieneee.autohotspot.privilege

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Stages the shell-UID daemon dex to /data/local/tmp over an ADB shell connection and
 * launches it under the shell UID via `app_process`, then probes its loopback TCP socket.
 */
class DaemonLauncher(private val context: Context) {

    private val appContext = context.applicationContext

    /**
     * True only when OUR daemon (the one holding the current token) is answering on the loopback
     * socket. A bare TCP connect is not sufficient: a STALE daemon holding the port with an OLD
     * token (e.g. after an app data-clear regenerated the token) would accept the connection yet
     * reject every real request with `ERR unauthorized`, making the app falsely report "Ready".
     * So we authenticate: send `<token>\tSTATUS` and require a non-`ERR unauthorized` reply.
     */
    suspend fun isDaemonRunning(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val token = DaemonToken.get(appContext)
            Socket().use { sock ->
                sock.connect(InetSocketAddress("127.0.0.1", PORT), 800)
                sock.soTimeout = 800
                sock.getOutputStream().apply {
                    write("$token\tSTATUS\n".toByteArray())
                    flush()
                }
                val reply = BufferedReader(InputStreamReader(sock.getInputStream())).readLine()
                // ON / OFF / ERR_UNSUPPORTED — anything except an auth rejection — means it's ours.
                reply != null && reply != "ERR unauthorized"
            }
        }.getOrDefault(false)
    }

    /**
     * Push the daemon dex and launch it. [host]/[port] address a wireless-debugging
     * *connect* endpoint (localhost).
     *
     * The daemon enforces token auth: it reads the expected shared token from args[0] and
     * rejects TCP requests whose token differs (TCP can't read the peer UID). We therefore pass
     * the shared token as the first program argument after the class name.
     */
    suspend fun arm(host: String, port: Int): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            // The launch backgrounds a setsid-detached daemon; the shell stream closing right after
            // surfaces as "Stream closed" from libadb even though the daemon started fine. Swallow it
            // and treat the daemon's own loopback TCP socket as the source of truth.
            runCatching {
                AdbManager.shell(appContext, host, port, listOf(stageAndLaunchCommand())).getOrThrow()
            }
            if (!awaitDaemon()) throw IOException("daemon did not bind its socket after launch")
        }
    }

    /**
     * Host/port-free counterpart to [arm]: stages the dex and launches the daemon over
     * [AdbManager.autoShell], which mDNS-discovers and (re)connects to adbd as needed. Reuses the
     * exact same staging + launch strings — including the shared-token auth arg — as [arm].
     */
    suspend fun armAuto(connectTimeoutMs: Long = 20_000): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            // Establish/verify the connection first so its sentinel failures (PAIRING_REQUIRED /
            // ADBD_UNREACHABLE) propagate and the UI can guide the user precisely.
            AdbManager.autoConnect(appContext, connectTimeoutMs).getOrThrow()
            // Stage + launch the detached daemon. libadb reports the shell stream closing after the
            // backgrounded launch as "Stream closed" — not a failure — so swallow it and verify the
            // daemon via its socket instead.
            runCatching {
                AdbManager.autoShell(appContext, listOf(stageAndLaunchCommand()), connectTimeoutMs)
                    .getOrThrow()
            }
            if (!awaitDaemon()) throw IOException("daemon did not bind its socket after launch")
        }
    }

    /**
     * Poll the daemon's loopback TCP socket so a just-launched daemon has time to bind. `app_process`
     * cold start (dex load + ART init) can take several seconds on first launch, so allow ~10s.
     */
    private suspend fun awaitDaemon(attempts: Int = 20, intervalMs: Long = 500): Boolean {
        repeat(attempts) {
            if (isDaemonRunning()) return true
            delay(intervalMs)
        }
        return isDaemonRunning()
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
     * Stage the dex AND launch the daemon in ONE shell command / one ADB stream. Doing this as two
     * separate openStream() calls on the same libadb connection made the second (launch) stream fail
     * with "Stream closed" on-device, so the daemon never started. The trailing `sleep 1` keeps the
     * shell (and thus the ADB stream) alive just long enough for the setsid-detached daemon to bind
     * its loopback TCP socket before the stream is torn down.
     */
    private fun stageAndLaunchCommand(): String =
        launchCommand(dexBase64, DaemonToken.get(appContext))

    companion object {
        // Must match DaemonMain.PORT in the daemon module (separate module — can't share a
        // constant, so both sides keep the literal in sync).
        const val PORT = 47837
        private const val DEX_ASSET = "hotspot-daemon.dex"
        private const val DEX_PATH = "/data/local/tmp/hotspot-daemon.dex"
        private const val DAEMON_MAIN = "com.stieneee.autohotspot.daemon.DaemonMain"

        /**
         * The single shell command that stages the dex and launches the helper. It first kills any
         * helper left from an earlier session (one that outlived a session because the owner's own
         * USB debugging kept adbd up), which would otherwise hold the port with an old token.
         *
         * The pkill pattern is a regex written with a bracket (`Daemon[M]ain`) so it matches the
         * real class name in the helper's command line but not its own text: the pattern appears in
         * the `sh -c` line adbd runs, and an unbroken class name there would make pkill kill the
         * launching shell.
         */
        internal fun launchCommand(dexBase64: String, token: String): String =
            "echo $dexBase64 | base64 -d > $DEX_PATH; " +
                "pkill -f 'daemon.Daemon[M]ain'; " +
                "CLASSPATH=$DEX_PATH setsid app_process /system/bin " +
                "$DAEMON_MAIN $token </dev/null >/dev/null 2>&1 & sleep 1"
    }
}
