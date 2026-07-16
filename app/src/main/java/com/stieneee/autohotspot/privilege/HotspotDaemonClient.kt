package com.stieneee.autohotspot.privilege

import android.net.LocalSocket
import android.net.LocalSocketAddress
import com.stieneee.autohotspot.core.HotspotState
import com.stieneee.autohotspot.core.SoftApConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader

class HotspotDaemonClient(
    private val socketName: String = "auto_hotspot_daemon",
) : Hotspot {

    private suspend fun exchange(request: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            LocalSocket().use { sock ->
                sock.connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))
                sock.soTimeout = 5000
                sock.outputStream.write((request + "\n").toByteArray())
                sock.outputStream.flush()
                BufferedReader(InputStreamReader(sock.inputStream)).readLine()
            }
        }.getOrNull()
    }

    override suspend fun on(cfg: SoftApConfig): HotspotResult {
        val sec = if (cfg.password.isBlank()) "open" else "wpa2"
        val resp = exchange("START\t${cfg.ssid}\t$sec\t${cfg.password}\t${cfg.band}")
            ?: return HotspotResult.Unavailable
        return if (resp == "OK") HotspotResult.Ok else HotspotResult.Error(resp)
    }

    override suspend fun off(): HotspotResult {
        val resp = exchange("STOP") ?: return HotspotResult.Unavailable
        return if (resp == "OK") HotspotResult.Ok else HotspotResult.Error(resp)
    }

    override suspend fun status(): HotspotState = when (exchange("STATUS")) {
        "ON" -> HotspotState.ON
        "OFF" -> HotspotState.OFF
        else -> HotspotState.UNKNOWN
    }
}
