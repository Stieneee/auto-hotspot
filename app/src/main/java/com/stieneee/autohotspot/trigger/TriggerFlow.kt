package com.stieneee.autohotspot.trigger

import com.stieneee.autohotspot.core.AutoHotspotState
import com.stieneee.autohotspot.core.HotspotAction
import com.stieneee.autohotspot.core.HotspotState
import com.stieneee.autohotspot.core.SoftApConfig
import com.stieneee.autohotspot.core.StateMachine
import com.stieneee.autohotspot.core.TriggerEvent
import com.stieneee.autohotspot.privilege.HotspotResult
import com.stieneee.autohotspot.privilege.HotspotSessions
import com.stieneee.autohotspot.privilege.SessionResult

/**
 * What one trigger event decided and did. [session] is null when no session was opened; its value
 * is null when the hotspot was already on, so no `on` call was made.
 */
data class OnOutcome(
    val state: AutoHotspotState,
    val actions: List<HotspotAction>,
    val session: SessionResult<HotspotResult?>?,
)

/** Pure decide-and-act logic for triggers, kept free of Android so it is unit-testable. */
object TriggerFlow {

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
    ): Pair<AutoHotspotState, Boolean> {
        val d = StateMachine.onOffTimerFired(state)
        if (HotspotAction.TurnOff !in d.actions) return d.newState to false
        val session = sessions.run { it.off() }
        val ok = session is SessionResult.Done && session.value is HotspotResult.Ok
        // On failure keep ownership, else the hotspot is left on with no owner and no timer.
        return if (ok) d.newState to false else state.copy(ownedByApp = true) to true
    }
}
