package com.stieneee.autohotspot.privilege

import com.stieneee.autohotspot.core.HotspotState
import com.stieneee.autohotspot.core.SoftApConfig
import kotlinx.coroutines.delay

/**
 * The request/response decisions for talking to the helper, free of sockets so they are unit-testable.
 * [exchange] sends one request with the given read timeout and returns the one-line reply, or null
 * when there was none. A cold helper can answer late, so a missing or timed-out start is verified
 * with STATUS before it is reported as a failure.
 */
internal class HotspotProtocol(
    private val exchange: suspend (request: String, readTimeoutMs: Long) -> String?,
    private val pause: suspend (ms: Long) -> Unit = { delay(it) },
) : Hotspot {

    companion object {
        const val STATUS_TIMEOUT_MS = 5_000L
        const val STATUS_RETRY_TIMEOUT_MS = 3_000L
        const val VERIFY_STATUS_TIMEOUT_MS = 2_000L
        const val START_TIMEOUT_MS = 10_000L
        const val STOP_TIMEOUT_MS = 6_000L
        const val VERIFY_POLLS = 3
        const val VERIFY_INTERVAL_MS = 1_000L
        const val RETRY_PAUSE_MS = 1_000L

        const val REASON_NO_REPLY = "helper did not answer"
        const val REASON_START_TIMEOUT = "hotspot start timed out"
        const val REASON_UNSUPPORTED = "helper could not reach tethering"
        const val REASON_HELPER_ERROR = "helper reported an error"

        private const val UNSUPPORTED = "ERR_UNSUPPORTED"
        private const val START_TIMEOUT_REPLY = "ERR_UNSUPPORTED start timeout"
    }

    override suspend fun on(cfg: SoftApConfig): HotspotResult {
        val first = exchange("START_SAVED", START_TIMEOUT_MS)
        if (first != null && first.startsWith(UNSUPPORTED) && !first.startsWith(START_TIMEOUT_REPLY)) {
            if (cfg.ssid.isNotBlank()) return customStart(cfg)
            // Nothing to fall back to. A failed helper set-up is no longer cached, so once more may work.
            pause(RETRY_PAUSE_MS)
            val second = exchange("START_SAVED", START_TIMEOUT_MS)
            if (second != null && second.startsWith(UNSUPPORTED) && !second.startsWith(START_TIMEOUT_REPLY)) {
                return HotspotResult.Error(REASON_UNSUPPORTED)
            }
            return startOutcome(second)
        }
        return startOutcome(first)
    }

    private suspend fun customStart(cfg: SoftApConfig): HotspotResult {
        val sec = if (cfg.password.isBlank()) "open" else "wpa2"
        return startOutcome(
            exchange("START\t${cfg.ssid}\t$sec\t${cfg.password}\t${cfg.band}", START_TIMEOUT_MS),
        )
    }

    /** Steps 2-3 and 5 for a reply to a start request (not an unsupported one). */
    private suspend fun startOutcome(reply: String?): HotspotResult = when {
        reply == "OK" -> HotspotResult.Ok
        reply == null -> if (becomes("ON")) HotspotResult.Ok else HotspotResult.Error(REASON_NO_REPLY)
        reply.startsWith(START_TIMEOUT_REPLY) ->
            if (becomes("ON")) HotspotResult.Ok else HotspotResult.Error(REASON_START_TIMEOUT)
        reply.startsWith(UNSUPPORTED) -> HotspotResult.Error(REASON_UNSUPPORTED)
        else -> HotspotResult.Error(REASON_HELPER_ERROR)
    }

    override suspend fun off(): HotspotResult {
        val saved = exchange("STOP_SAVED", STOP_TIMEOUT_MS)
        val reply = if (saved != null && saved.startsWith(UNSUPPORTED)) {
            exchange("STOP", STOP_TIMEOUT_MS)
        } else {
            saved
        }
        return when {
            reply == "OK" -> HotspotResult.Ok
            reply == null -> if (becomes("OFF")) HotspotResult.Ok else HotspotResult.Error(REASON_NO_REPLY)
            else -> HotspotResult.Error(REASON_HELPER_ERROR)
        }
    }

    override suspend fun status(): HotspotState {
        // One retry when there was no reply at all; a reply that is not ON/OFF is final.
        val reply = exchange("STATUS", STATUS_TIMEOUT_MS) ?: exchange("STATUS", STATUS_RETRY_TIMEOUT_MS)
        return when (reply) {
            "ON" -> HotspotState.ON
            "OFF" -> HotspotState.OFF
            else -> HotspotState.UNKNOWN
        }
    }

    /**
     * Polls STATUS up to [VERIFY_POLLS] times; true as soon as it reports [wanted].
     * Deliberate limit: for a start this cannot tell "our start completed" from "the hotspot was
     * already on". The caller only reaches on() when status() was not ON, so that only happens
     * when status was UNKNOWN; we still return Ok, because an unowned hotspot that is never
     * switched off is the worse outcome.
     */
    private suspend fun becomes(wanted: String): Boolean {
        repeat(VERIFY_POLLS) { i ->
            if (i > 0) pause(VERIFY_INTERVAL_MS)
            if (exchange("STATUS", VERIFY_STATUS_TIMEOUT_MS) == wanted) return true
        }
        return false
    }
}
