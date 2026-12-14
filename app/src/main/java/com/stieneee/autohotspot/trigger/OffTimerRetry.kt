package com.stieneee.autohotspot.trigger

import com.stieneee.autohotspot.core.AppSettings
import com.stieneee.autohotspot.core.AutoHotspotState
import com.stieneee.autohotspot.core.PrivilegeState
import com.stieneee.autohotspot.privilege.SessionResult
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
 * Set-up is Ready: a failed switch-off that is waiting for its retry may run now (if the app can
 * act, see [runOffTimerNowIfDue]). Only a pending retry counts, so a normal off-delay is never
 * cut short.
 */
fun offTimerShouldRunNow(trigger: AutoHotspotState, privilege: PrivilegeState): Boolean =
    trigger.ownedByApp && trigger.activeTriggers.isEmpty() && privilege.offRetries > 0

/**
 * The app owns the hotspot, no trigger is active, and yet no off-timer alarm is pending: the
 * timer was lost (an upgrade from the WorkManager timer, a force-stop, a refused exact alarm, a
 * race), and without a safety net nothing would ever switch the hotspot off.
 */
fun offTimerMissing(trigger: AutoHotspotState, alarmPending: Boolean): Boolean =
    trigger.ownedByApp && trigger.activeTriggers.isEmpty() && !alarmPending

/**
 * The safety net: under [lock] (so it cannot see a trigger's half-done change), schedules a
 * missing off-timer with the normal off-delay, not at once, since the owner may have just left
 * the car. Returns whether it scheduled one.
 */
internal suspend fun restoreOffTimerIfMissing(
    load: suspend () -> AppSettings,
    alarmPending: () -> Boolean,
    schedule: (delayMinutes: Int) -> Unit,
    lock: Mutex = TriggerLock.mutex,
): Boolean = lock.withLock {
    val s = load()
    if (!offTimerMissing(s.state, alarmPending())) return@withLock false
    schedule(s.offDelayMinutes)
    true
}

/**
 * What the off-timer does after one firing: log, persist the retry record and schedule the retry
 * ([schedule] takes minutes), or reset the record after a switch-off (or nothing to do) and
 * cancel any other pending off-timer ([cancelOthers]): with the hotspot off or a trigger active it
 * has nothing to do, and would only write a stray "Off-timer fired" (one the safety net restored
 * while this fire waited for the lock, say).
 */
internal suspend fun reportOffTimer(
    wasOwned: Boolean,
    out: OffOutcome,
    offDelayMinutes: Int,
    took: String,
    record: suspend () -> PrivilegeState,
    persist: suspend ((PrivilegeState) -> PrivilegeState) -> Unit,
    schedule: (delayMinutes: Int) -> Unit,
    logTimer: (String) -> Unit,
    logHotspot: (String) -> Unit,
    cancelOthers: () -> Unit = {},
) {
    if (out.retry) {
        val current = record()
        val reason = offFailureReason(out.session)
        if (OffTimerLog.logsFailure(current, reason)) logTimer(offFailedLine(out.session, took))
        persist { OffTimerLog.afterFailure(it, reason) }
        // Last: the record is persisted before the retry exists, so a retry that fires (or a
        // process that dies) right after scheduling never sees a stale record.
        schedule(offRetryDelayMinutes(current.offRetries, offDelayMinutes))
    } else {
        persist(OffTimerLog::reset)
        cancelOthers()
        if (wasOwned && !out.state.ownedByApp) logHotspot("Hotspot turned off ($took)")
    }
}

/**
 * Runs a pending off-timer retry now when it is [due] and the app can act: an already-primed
 * set-up is Ready without connecting to anything, so without the loopback check a periodic check
 * would replace the backed-off retry with an immediate, blocked one every time.
 */
suspend fun runOffTimerNowIfDue(
    due: suspend () -> Boolean,
    loopbackBlocked: suspend () -> Boolean,
    runNow: suspend () -> Unit,
) {
    if (due() && !loopbackBlocked()) runNow()
}
