package com.stieneee.autohotspot.privilege

/**
 * Shared "the daemon went away — bring it back and try again" wrapper for hotspot actuation.
 *
 * The daemon is a shell-UID process that Android is free to kill (reboot, low memory, the ADB
 * session dropping). When it is gone, [Hotspot] calls fail with [HotspotResult.Unavailable] after a
 * socket timeout. Both the turn-ON and turn-OFF paths need the same recovery, so it lives here
 * rather than being inlined in one of them — previously only the ON path re-armed, which left the
 * off-timer failing on its first attempt whenever the daemon had been reaped.
 *
 * Contract:
 * - [attempt] is run once; any result other than [HotspotResult.Unavailable] is returned as-is.
 *   [HotspotResult.Error] means the daemon *answered* and refused, so re-arming cannot help.
 * - On [HotspotResult.Unavailable], [rearm] runs. If it reports success, [onRearmed] is invoked
 *   (for logging) and [attempt] is retried exactly ONCE — never more, so a persistently dead daemon
 *   cannot stack socket timeouts inside a bounded broadcast/worker window.
 * - If [rearm] reports failure, the first result is returned without a retry.
 */
suspend fun attemptWithSelfHeal(
    attempt: suspend () -> HotspotResult,
    rearm: suspend () -> Boolean,
    onRearmed: suspend () -> Unit = {},
): HotspotResult {
    val first = attempt()
    if (first !is HotspotResult.Unavailable) return first
    if (!rearm()) return first
    onRearmed()
    return attempt()
}
