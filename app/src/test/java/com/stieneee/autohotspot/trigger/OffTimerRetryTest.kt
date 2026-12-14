package com.stieneee.autohotspot.trigger

import com.stieneee.autohotspot.core.AutoHotspotState
import com.stieneee.autohotspot.core.PrivilegeState
import com.stieneee.autohotspot.core.TriggerSource
import com.stieneee.autohotspot.privilege.HotspotProtocol
import com.stieneee.autohotspot.privilege.HotspotResult
import com.stieneee.autohotspot.privilege.PrivilegedSession
import com.stieneee.autohotspot.privilege.SessionResult
import com.stieneee.autohotspot.core.AppSettings
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OffTimerRetryTest {
    @Test fun firstRetryWaitsTheOffDelayWithAOneMinuteFloor() {
        assertEquals(5, offRetryDelayMinutes(0, 5))
        assertEquals(1, offRetryDelayMinutes(0, 0))
        assertEquals(1, offRetryDelayMinutes(0, 1))
    }

    @Test fun secondRetryWaitsTenMinutes() {
        assertEquals(10, offRetryDelayMinutes(1, 5))
        assertEquals(10, offRetryDelayMinutes(1, 0))
    }

    @Test fun thirdAndLaterRetriesWaitThirtyMinutes() {
        assertEquals(30, offRetryDelayMinutes(2, 5))
        assertEquals(30, offRetryDelayMinutes(3, 5))
        assertEquals(30, offRetryDelayMinutes(500, 0))
    }

    private val blocked = SessionResult.Failed(PrivilegedSession.BLOCKED)
    private val busy = SessionResult.Failed(PrivilegedSession.BUSY)

    @Test fun reasonIsTheFixedWordingWithoutTheDuration() {
        assertEquals("blocked by battery optimisation", offFailureReason(blocked))
        assertEquals(HotspotProtocol.REASON_NO_REPLY,
            offFailureReason(SessionResult.Done(HotspotResult.Error(HotspotProtocol.REASON_NO_REPLY))))
    }

    @Test fun firstFireIsLoggedAndRetriesAreNot() {
        val fresh = PrivilegeState()
        assertTrue(OffTimerLog.logsFired(fresh))
        val retrying = OffTimerLog.afterFailure(fresh, offFailureReason(blocked))
        assertEquals(1, retrying.offRetries)
        assertFalse(OffTimerLog.logsFired(retrying))
        assertFalse(OffTimerLog.logsFired(OffTimerLog.afterFailure(retrying, offFailureReason(blocked))))
    }

    @Test fun sameReasonIsSuppressedAndANewReasonIsLogged() {
        val fresh = PrivilegeState()
        assertTrue(OffTimerLog.logsFailure(fresh, offFailureReason(blocked)))
        val once = OffTimerLog.afterFailure(fresh, offFailureReason(blocked))
        assertFalse(OffTimerLog.logsFailure(once, offFailureReason(blocked)))
        assertTrue(OffTimerLog.logsFailure(once, offFailureReason(busy)))
        val changed = OffTimerLog.afterFailure(once, offFailureReason(busy))
        assertEquals(2, changed.offRetries)
        assertFalse(OffTimerLog.logsFailure(changed, offFailureReason(busy)))
        assertTrue(OffTimerLog.logsFailure(changed, offFailureReason(blocked)))
    }

    @Test fun successResets() {
        val failing = OffTimerLog.afterFailure(
            OffTimerLog.afterFailure(PrivilegeState(), offFailureReason(blocked)), offFailureReason(blocked))
        val reset = OffTimerLog.reset(failing)
        assertEquals(0, reset.offRetries)
        assertNull(reset.lastOffFailure)
        assertTrue(OffTimerLog.logsFired(reset))
        assertTrue(OffTimerLog.logsFailure(reset, offFailureReason(blocked)))
    }

    @Test fun anHoursLongOutageWritesTwoLines() {
        var state = PrivilegeState()
        var lines = 0
        repeat(40) {
            if (OffTimerLog.logsFired(state)) lines++
            val reason = offFailureReason(blocked)
            if (OffTimerLog.logsFailure(state, reason)) lines++
            state = OffTimerLog.afterFailure(state, reason)
        }
        assertEquals(2, lines)
    }

    private class Recorder {
        val calls = mutableListOf<String>()
        var record = PrivilegeState()
        suspend fun report(wasOwned: Boolean, out: OffOutcome, offDelayMinutes: Int = 5) = reportOffTimer(
            wasOwned = wasOwned,
            out = out,
            offDelayMinutes = offDelayMinutes,
            took = "1.0 s",
            record = { record },
            persist = { t -> calls += "persist"; record = t(record) },
            schedule = { calls += "schedule:$it" },
            logTimer = { calls += "timer:$it" },
            logHotspot = { calls += "hotspot:$it" },
        )
    }

    private val failedOff = OffOutcome(AutoHotspotState(emptySet(), true), retry = true, session = blocked)

    @Test fun retryRecordIsPersistedBeforeTheRetryIsScheduled() = runTest {
        // A retry may fire (or the process die) right after scheduling: the record must already be saved.
        val r = Recorder()
        r.report(wasOwned = true, out = failedOff)
        assertEquals(
            listOf(
                "timer:Hotspot off failed — blocked by battery optimisation (1.0 s), retry scheduled",
                "persist",
                "schedule:5",
            ),
            r.calls,
        )
        assertEquals("schedule is last", "schedule:5", r.calls.last())
        assertEquals(1, r.record.offRetries)
    }

    @Test fun repeatedFailuresLogOnceAndBackOff() = runTest {
        val r = Recorder()
        repeat(3) { r.report(wasOwned = true, out = failedOff) }
        assertEquals(1, r.calls.count { it.startsWith("timer:") })
        assertEquals(listOf("schedule:5", "schedule:10", "schedule:30"), r.calls.filter { it.startsWith("schedule:") })
    }

    @Test fun successResetsTheRecordAndLogsTheSwitchOff() = runTest {
        val r = Recorder()
        r.record = PrivilegeState(offRetries = 3, lastOffFailure = "blocked by battery optimisation")
        r.report(wasOwned = true, out = OffOutcome(AutoHotspotState(), retry = false))
        assertEquals(listOf("persist", "hotspot:Hotspot turned off (1.0 s)"), r.calls)
        assertEquals(0, r.record.offRetries)
        assertNull(r.record.lastOffFailure)
    }

    private suspend fun cancelsAfter(out: OffOutcome): List<String> {
        val calls = mutableListOf<String>()
        reportOffTimer(
            wasOwned = true, out = out, offDelayMinutes = 5, took = "1.0 s",
            record = { PrivilegeState() },
            persist = { calls += "persist" },
            schedule = { calls += "schedule:$it" },
            logTimer = {}, logHotspot = {},
            cancelOthers = { calls += "cancel" },
        )
        return calls
    }

    @Test fun aCompletedRunCancelsAnyOtherPendingTimer() = runTest {
        // E.g. one the safety net restored while this alarm's receiver waited for the lock: once
        // the hotspot is off (or a trigger is active) it could only write a stray "Off-timer fired".
        assertEquals(listOf("persist", "cancel"), cancelsAfter(OffOutcome(AutoHotspotState(), retry = false)))
    }

    @Test fun aFailedRunCancelsNothingAndSchedulesItsRetry() = runTest {
        assertEquals(listOf("persist", "schedule:5"), cancelsAfter(failedOff))
    }

    private val retrying = PrivilegeState(offRetries = 1, lastOffFailure = "blocked by battery optimisation")

    @Test fun anOwnedIdleHotspotWithAPendingRetryRunsNow() =
        assertTrue(offTimerShouldRunNow(AutoHotspotState(emptySet(), ownedByApp = true), retrying))

    @Test fun nothingRunsNowWithoutAPendingRetry() =
        assertFalse(offTimerShouldRunNow(AutoHotspotState(emptySet(), ownedByApp = true), PrivilegeState()))

    @Test fun nothingRunsNowWhenNotOwnedOrATriggerIsActive() {
        assertFalse(offTimerShouldRunNow(AutoHotspotState(emptySet(), ownedByApp = false), retrying))
        assertFalse(offTimerShouldRunNow(AutoHotspotState(setOf(TriggerSource.BLUETOOTH), ownedByApp = true), retrying))
    }

    private val ownedIdle = AutoHotspotState(emptySet(), ownedByApp = true)

    @Test fun anOwnedIdleHotspotWithNoAlarmIsMissingItsTimer() =
        assertTrue(offTimerMissing(ownedIdle, alarmPending = false))

    @Test fun aPendingAlarmIsNotMissing() =
        assertFalse(offTimerMissing(ownedIdle, alarmPending = true))

    @Test fun anActiveTriggerNeedsNoTimer() =
        assertFalse(offTimerMissing(AutoHotspotState(setOf(TriggerSource.CHARGER), ownedByApp = true), alarmPending = false))

    @Test fun aHotspotTheAppDoesNotOwnNeedsNoTimer() =
        assertFalse(offTimerMissing(AutoHotspotState(emptySet(), ownedByApp = false), alarmPending = false))

    @Test fun aMissingTimerIsRestoredWithTheOffDelayUnderTheLock() = runTest {
        val lock = Mutex()
        val scheduled = mutableListOf<String>()
        restoreOffTimerIfMissing(
            load = { AppSettings(offDelayMinutes = 7, state = ownedIdle) },
            alarmPending = { false },
            schedule = { scheduled += "$it:${lock.isLocked}" },
            lock = lock,
        )
        assertEquals(listOf("7:true"), scheduled)
    }

    @Test fun aPendingTimerIsLeftAlone() = runTest {
        val scheduled = mutableListOf<Int>()
        restoreOffTimerIfMissing(
            load = { AppSettings(offDelayMinutes = 7, state = ownedIdle) },
            alarmPending = { true },
            schedule = { scheduled += it },
            lock = Mutex(),
        )
        assertTrue(scheduled.isEmpty())
    }
}
