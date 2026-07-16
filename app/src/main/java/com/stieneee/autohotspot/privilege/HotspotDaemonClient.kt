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
                sock.soTimeout = 3000
                sock.outputStream.write((request + "\n").toByteArray())
                sock.outputStream.flush()
                BufferedReader(InputStreamReader(sock.inputStream)).readLine()
            }
        }.getOrNull()
    }

    override suspend fun on(cfg: SoftApConfig): HotspotResult {
        // Always try the saved (Settings-configured) hotspot first. Only when the
        // daemon reports the saved path is unsupported AND the user configured a
        // custom SSID do we fall back to running our own start-softap access point.
        val saved = exchange("START_SAVED") ?: return HotspotResult.Unavailable
        when {
            saved == "OK" -> return HotspotResult.Ok
            saved.startsWith("ERR_UNSUPPORTED") -> {
                // Saved-config path unavailable on this device. Fall back to a custom
                // AP only if the user provided an SSID to run; otherwise there is
                // nothing to fall back to -> Unavailable (dispatcher shows the prompt).
                if (cfg.ssid.isBlank()) return HotspotResult.Unavailable
            }
            else -> return HotspotResult.Error(saved)
        }

        val sec = if (cfg.password.isBlank()) "open" else "wpa2"
        val resp = exchange("START\t${cfg.ssid}\t$sec\t${cfg.password}\t${cfg.band}")
            ?: return HotspotResult.Unavailable
        return if (resp == "OK") HotspotResult.Ok else HotspotResult.Error(resp)
    }

    override suspend fun off(): HotspotResult {
        // Stop the saved-config tethering first; if that path is unsupported, fall
        // back to stop-softap so the AP is stopped regardless of how it was started.
        val saved = exchange("STOP_SAVED") ?: return HotspotResult.Unavailable
        when {
            saved == "OK" -> return HotspotResult.Ok
            saved.startsWith("ERR_UNSUPPORTED") -> { /* fall through to stop-softap */ }
            else -> return HotspotResult.Error(saved)
        }

        val resp = exchange("STOP") ?: return HotspotResult.Unavailable
        return if (resp == "OK") HotspotResult.Ok else HotspotResult.Error(resp)
    }

    override suspend fun status(): HotspotState = when (exchange("STATUS")) {
        "ON" -> HotspotState.ON
        "OFF" -> HotspotState.OFF
        else -> HotspotState.UNKNOWN
    }
}
