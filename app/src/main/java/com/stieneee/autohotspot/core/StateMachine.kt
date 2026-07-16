package com.stieneee.autohotspot.core

object StateMachine {
    data class Decision(val newState: AutoHotspotState, val actions: List<HotspotAction>)

    fun reduce(
        state: AutoHotspotState,
        event: TriggerEvent,
        hotspotState: HotspotState,
        offDelayMinutes: Int,
    ): Decision {
        val wasEmpty = state.activeTriggers.isEmpty()
        val triggers =
            if (event.active) state.activeTriggers + event.source
            else state.activeTriggers - event.source
        val actions = mutableListOf<HotspotAction>()
        var owned = state.ownedByApp

        if (event.active && wasEmpty && triggers.isNotEmpty()) {
            actions += HotspotAction.CancelOffTimer
            // Only turn on (and take ownership) if it is not already on by someone else.
            if (hotspotState != HotspotState.ON) {
                actions += HotspotAction.TurnOn
                owned = true
            }
        } else if (event.active) {
            actions += HotspotAction.CancelOffTimer
        }

        if (!event.active && triggers.isEmpty() && owned) {
            actions += HotspotAction.StartOffTimer(offDelayMinutes)
        }

        return Decision(state.copy(activeTriggers = triggers, ownedByApp = owned), actions)
    }

    fun onOffTimerFired(state: AutoHotspotState): Decision {
        return if (state.activeTriggers.isEmpty() && state.ownedByApp) {
            Decision(state.copy(ownedByApp = false), listOf(HotspotAction.TurnOff))
        } else {
            Decision(state, listOf(HotspotAction.None))
        }
    }
}
