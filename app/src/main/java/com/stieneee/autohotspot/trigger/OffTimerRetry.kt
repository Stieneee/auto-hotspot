package com.stieneee.autohotspot.trigger

import com.stieneee.autohotspot.core.AutoHotspotState
import com.stieneee.autohotspot.core.PrivilegeState
import com.stieneee.autohotspot.privilege.SessionResult

/**
 * Minutes until the next try of a failed switch-off. [retries] is how many retries this timer
 * has already had: the first waits the off-delay (at least a minute, so a 0-minute setting cannot
 * spin a tight loop), the second ten minutes, every later one thirty.
 */
fun offRetryDelayMinutes(retries: Int, offDelayMinutes: Int): Int = when {
    retries <= 0 -> maxOf(offDelayMinutes, 1)
    retries == 1 -> 10
    else -> 30
}

/** The fixed reason of a failed switch-off, without its duration, for comparing with the last one. */
internal fun offFailureReason(r: SessionResult<*>?): String = r?.let { sessionFailureText(it) } ?: "off failed"

/**
 * What one off-timer firing writes to the activity log, decided from the persisted retry record,
 * so an outage that lasts hours writes "Off-timer fired" and one failure line, not hundreds.
 */
internal object OffTimerLog {
    /** "Off-timer fired" is written for the first fire of a timer only, not for its retries. */
    fun logsFired(state: PrivilegeState): Boolean = state.offRetries == 0

    /** A failure line is written only when its reason differs from the last one written. */
    fun logsFailure(state: PrivilegeState, reason: String): Boolean = reason != state.lastOffFailure

    /** After a failed switch-off: one more retry, and [reason] is now the last one written. */
    fun afterFailure(state: PrivilegeState, reason: String): PrivilegeState =
        state.copy(offRetries = state.offRetries + 1, lastOffFailure = reason)

    /** A switch-off that succeeded, or a timer cancelled or newly started by a trigger. */
    fun reset(state: PrivilegeState): PrivilegeState = state.copy(offRetries = 0, lastOffFailure = null)
}

/**
 * Set-up is Ready, so the app can act again: a failed switch-off that is waiting for its retry
 * should run now. Only a pending retry counts, so a normal off-delay is never cut short.
 */
fun offTimerShouldRunNow(trigger: AutoHotspotState, privilege: PrivilegeState): Boolean =
    trigger.ownedByApp && trigger.activeTriggers.isEmpty() && privilege.offRetries > 0
