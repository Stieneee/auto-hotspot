// SetupPolicy.kt
package com.stieneee.autohotspot.core

data class SetupInputs(
    val primed: Boolean,
    val hasPermission: Boolean,
    val wirelessDebuggingOn: Boolean,
    val onWifi: Boolean,
    val fingerprint: String?,
    val knownNetworks: Set<String>,
    val refusal: Refusal?,
    val ownerPresent: Boolean,
    val nowMs: Long,
    /** Consecutive failed set-up attempts and when the last one failed, for back-off. */
    val setupFailures: Int = 0,
    val lastSetupFailureAtMs: Long? = null,
)

sealed interface SetupDecision {
    data object AlreadyPrimed : SetupDecision
    data object NeedsPairing : SetupDecision
    data object WaitForKnownWifi : SetupDecision
    data object BackingOff : SetupDecision
    data class Attempt(val switchWirelessOn: Boolean, val switchWirelessOffAfter: Boolean) : SetupDecision
}

object SetupPolicy {
    private const val TWO_HOURS_MS = 2L * 60 * 60 * 1000
    private const val ONE_DAY_MS = 24L * 60 * 60 * 1000

    fun decide(i: SetupInputs): SetupDecision {
        if (i.primed) return SetupDecision.AlreadyPrimed
        if (i.wirelessDebuggingOn) {
            // A pending refusal for this network means someone answered our dialog late.
            val lateAnswer = i.fingerprint != null && i.refusal?.fingerprint == i.fingerprint
            return SetupDecision.Attempt(switchWirelessOn = false, switchWirelessOffAfter = lateAnswer)
        }
        if (!i.hasPermission) return SetupDecision.NeedsPairing
        if (!i.onWifi || i.fingerprint == null) return SetupDecision.WaitForKnownWifi
        if (i.ownerPresent) return SetupDecision.Attempt(true, true)
        if (i.fingerprint !in i.knownNetworks) return SetupDecision.WaitForKnownWifi
        val r = i.refusal
        if (r != null && r.fingerprint == i.fingerprint && i.nowMs < r.lastAtMs + backoffMs(r.count)) {
            return SetupDecision.BackingOff
        }
        // A failing set-up backs off on the same schedule, so it does not re-run every check.
        val failedAt = i.lastSetupFailureAtMs
        if (i.setupFailures > 0 && failedAt != null && i.nowMs < failedAt + backoffMs(i.setupFailures)) {
            return SetupDecision.BackingOff
        }
        return SetupDecision.Attempt(true, true)
    }

    /** Wait after the nth refusal: next check, then 2 hours, then 24 hours. */
    fun backoffMs(refusalCount: Int): Long = when {
        refusalCount <= 1 -> 0L
        refusalCount == 2 -> TWO_HOURS_MS
        else -> ONE_DAY_MS
    }

    fun afterRefusal(previous: Refusal?, fingerprint: String, nowMs: Long): Refusal {
        val count = if (previous?.fingerprint == fingerprint) previous.count + 1 else 1
        return Refusal(fingerprint, count, nowMs)
    }
}
