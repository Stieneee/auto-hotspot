package com.stieneee.autohotspot.trigger

import com.stieneee.autohotspot.core.AppSettings
import com.stieneee.autohotspot.core.AutoHotspotState
import com.stieneee.autohotspot.core.HotspotAction
import com.stieneee.autohotspot.core.HotspotState
import com.stieneee.autohotspot.core.SoftApConfig
import com.stieneee.autohotspot.core.StateMachine
import com.stieneee.autohotspot.core.TriggerEvent
import com.stieneee.autohotspot.privilege.HotspotProtocol
import com.stieneee.autohotspot.privilege.HotspotResult
import com.stieneee.autohotspot.privilege.HotspotSessions
import com.stieneee.autohotspot.privilege.PrivilegedSession
import com.stieneee.autohotspot.privilege.SessionResult
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * What one trigger event decided and did. [session] is null when no session was opened; its value
 * is null when the hotspot was already on, so no `on` call was made.
 */
data class OnOutcome(
    val state: AutoHotspotState,
    val actions: List<HotspotAction>,
    val session: SessionResult<HotspotResult?>?,
)

/** What one off-timer firing did. [session] is null when no session was opened. */
data class OffOutcome(
    val state: AutoHotspotState,
    val retry: Boolean,
    val session: SessionResult<HotspotResult>? = null,
)

/**
 * Serialises trigger handling process-wide: each event reads the stored state, may run a
 * multi-second session, then writes. Two events interleaving would overwrite each other.
 */
object TriggerLock {
    val mutex = Mutex()
}

/** Pure decide-and-act logic for triggers, kept free of Android so it is unit-testable. */
object TriggerFlow {

    /**
     * The whole read → decide → act → persist sequence for one event, under [lock]. [report] runs
     * under the lock too, after [save], so off-timer scheduling keeps the events' order.
     */
    suspend fun handleEvent(
        event: TriggerEvent,
        load: suspend () -> AppSettings,
        sessions: HotspotSessions,
        save: suspend (AutoHotspotState) -> Unit,
        report: suspend (OnOutcome, tookMs: Long) -> Unit = { _, _ -> },
        elapsedMs: () -> Long = { 0L },
        lock: Mutex = TriggerLock.mutex,
    ): OnOutcome = lock.withLock { act(load(), event, sessions, save, report, elapsedMs) }

    /**
     * As [handleEvent], for a check that decides its event from the stored settings ([decide],
     * e.g. the charger watch): read, decide, act and persist all happen in one hold of [lock], so
     * the state acted on is the state read. [onDecided] (the trigger's log line) runs before the
     * act; no event opens no session and saves nothing.
     */
    suspend fun handleDecided(
        load: suspend () -> AppSettings,
        decide: suspend (AppSettings) -> ChargerStep,
        sessions: HotspotSessions,
        save: suspend (AutoHotspotState) -> Unit,
        onDecided: suspend (TriggerEvent) -> Unit = {},
        report: suspend (OnOutcome, tookMs: Long) -> Unit = { _, _ -> },
        elapsedMs: () -> Long = { 0L },
        lock: Mutex = TriggerLock.mutex,
    ): ChargerStep = lock.withLock {
        val s = load()
        val step = decide(s)
        val event = step.event ?: return@withLock step
        onDecided(event)
        act(s, event, sessions, save, report, elapsedMs)
        step
    }

    /** The act → persist → report part of one event; the caller holds the lock. */
    private suspend fun act(
        s: AppSettings,
        event: TriggerEvent,
        sessions: HotspotSessions,
        save: suspend (AutoHotspotState) -> Unit,
        report: suspend (OnOutcome, tookMs: Long) -> Unit,
        elapsedMs: () -> Long,
    ): OnOutcome {
        val cfg = SoftApConfig(s.hotspotSsid, s.hotspotPassword, s.hotspotBand)
        val started = elapsedMs()
        val out = onEvent(s.state, event, s.offDelayMinutes, cfg, sessions)
        val took = elapsedMs() - started
        save(out.state)
        report(out, took)
        return out
    }

    /**
     * As [handleEvent], for the off-timer. [onFired] runs first under the lock (so its read of the
     * retry record cannot interleave with another fire); [report] also gets the settings acted on.
     */
    suspend fun handleOffTimer(
        load: suspend () -> AppSettings,
        sessions: HotspotSessions,
        save: suspend (AutoHotspotState) -> Unit,
        onFired: suspend () -> Unit = {},
        report: suspend (AppSettings, OffOutcome, tookMs: Long) -> Unit = { _, _, _ -> },
        elapsedMs: () -> Long = { 0L },
        lock: Mutex = TriggerLock.mutex,
    ): OffOutcome = lock.withLock {
        onFired()
        val s = load()
        val started = elapsedMs()
        val out = onOffTimer(s.state, sessions)
        val took = elapsedMs() - started
        save(out.state)
        report(s, out, took)
        out
    }

    /** Decide and act for one trigger event. Opens a session only when the event is activating. */
    suspend fun onEvent(
        state: AutoHotspotState,
        event: TriggerEvent,
        offDelayMinutes: Int,
        cfg: SoftApConfig,
        sessions: HotspotSessions,
    ): OnOutcome {
        // Only an activating event on an empty trigger set can emit TurnOn, so only then is
        // hotspot access needed. A second trigger or a clearing event opens no session.
        if (!event.active || state.activeTriggers.isNotEmpty()) {
            val d = StateMachine.reduce(state, event, HotspotState.UNKNOWN, offDelayMinutes)
            return OnOutcome(d.newState, d.actions, null)
        }

        var decided: StateMachine.Decision? = null
        val session = sessions.run { hotspot ->
            val d = StateMachine.reduce(state, event, hotspot.status(), offDelayMinutes)
            decided = d
            if (HotspotAction.TurnOn in d.actions) hotspot.on(cfg) else null
        }

        if (session is SessionResult.Done) {
            val d = decided!!
            // Ownership is claimed only when on() returned Ok; otherwise the prior value stands.
            val owned = session.value is HotspotResult.Ok || state.ownedByApp
            return OnOutcome(d.newState.copy(ownedByApp = owned), d.actions, session)
        }

        val d = StateMachine.reduce(state, event, HotspotState.UNKNOWN, offDelayMinutes)
        return OnOutcome(d.newState.copy(ownedByApp = state.ownedByApp), d.actions, session)
    }

    /** Returns the state to persist and whether the off must be retried. */
    suspend fun onOffTimer(
        state: AutoHotspotState,
        sessions: HotspotSessions,
    ): OffOutcome {
        val d = StateMachine.onOffTimerFired(state)
        if (HotspotAction.TurnOff !in d.actions) return OffOutcome(d.newState, false)
        val session = sessions.run { it.off() }
        val ok = session is SessionResult.Done && session.value is HotspotResult.Ok
        // On failure keep ownership, else the hotspot is left on with no owner and no timer.
        return if (ok) OffOutcome(d.newState, false, session) else OffOutcome(state.copy(ownedByApp = true), true, session)
    }
}

/**
 * Fixed activity-log wording for why a session failed. Detail from the adb library (which can
 * carry addresses) never reaches the log; anything unrecognised is an "unexpected error".
 */
internal fun sessionFailureText(r: SessionResult<*>): String = when (r) {
    SessionResult.NotPrimed -> "restarted and waiting for home Wi-Fi"
    SessionResult.NeedsPairing -> "needs pairing"
    is SessionResult.Failed -> when (r.msg) {
        PrivilegedSession.BUSY -> "Auto-Hotspot was busy"
        PrivilegedSession.TIMED_OUT -> "timed out"
        PrivilegedSession.ADB_UNREACHABLE -> "could not reach adb"
        PrivilegedSession.USB_ON_FAILED -> "could not switch USB debugging on"
        PrivilegedSession.PORT_DID_NOT_OPEN -> "debugging port did not open"
        PrivilegedSession.BLOCKED -> "blocked by battery optimisation"
        else -> "unexpected error"
    }
    is SessionResult.Done -> helperFailureReason(r.value)
}

private val helperReasons = setOf(
    HotspotProtocol.REASON_NO_REPLY,
    HotspotProtocol.REASON_START_TIMEOUT,
    HotspotProtocol.REASON_UNSUPPORTED,
    HotspotProtocol.REASON_HELPER_ERROR,
)

/** One of the fixed reasons; raw helper or library text never gets through. */
private fun helperFailureReason(value: Any?): String =
    if (value is HotspotResult.Error && value.msg in helperReasons) value.msg
    else HotspotProtocol.REASON_HELPER_ERROR

internal fun onFailedLine(r: SessionResult<*>, took: String): String =
    "Hotspot on failed — ${sessionFailureText(r)} ($took)"

/** [r] is the failed session, or null when the session ran but the helper's off did not succeed. */
internal fun offFailedLine(r: SessionResult<*>?, took: String): String =
    if (r == null) "Hotspot off failed ($took), retry scheduled"
    else "Hotspot off failed — ${sessionFailureText(r)} ($took), retry scheduled"
