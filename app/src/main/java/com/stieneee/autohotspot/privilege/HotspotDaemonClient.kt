package com.stieneee.autohotspot.privilege

import android.content.Context
import com.stieneee.autohotspot.core.HotspotState
import com.stieneee.autohotspot.core.SoftApConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetSocketAddress
import java.net.Socket

class HotspotDaemonClient(
    private val context: Context,
    private val port: Int = DaemonLauncher.PORT,
) : Hotspot {

    private suspend fun exchange(request: String, readTimeoutMs: Long): String? = withContext(Dispatchers.IO) {
        runCatching {
            // Read per call: the token is rotated at every helper launch.
            val token = DaemonToken.get(context)
            Socket().use { sock ->
                sock.connect(InetSocketAddress("127.0.0.1", port), 3000)
                sock.soTimeout = readTimeoutMs.toInt()
                // Request framing: <token>\t<command>\n. The token is hex (no tab/newline),
                // so the daemon splits on the first tab; the command may contain further tabs.
                sock.getOutputStream().write(("$token\t$request\n").toByteArray())
                sock.getOutputStream().flush()
                BufferedReader(InputStreamReader(sock.getInputStream())).readLine()
            }
        }.getOrNull()
    }

    /** Asks the helper to exit. True when it acknowledged. Not part of [Hotspot]. */
    suspend fun shutdown(): Boolean = exchange("EXIT", 3000) == "OK"

    private val protocol = HotspotProtocol(::exchange)

    override suspend fun on(cfg: SoftApConfig): HotspotResult = protocol.on(cfg)

    override suspend fun off(): HotspotResult = protocol.off()

    override suspend fun status(): HotspotState = protocol.status()
}
