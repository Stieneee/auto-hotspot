// StateMachineTest.kt
package com.stieneee.autohotspot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StateMachineTest {
    private val off = HotspotState.OFF
    private val on = HotspotState.ON
    private fun s(vararg t: TriggerSource, owned: Boolean = false) =
        AutoHotspotState(t.toSet(), owned)

    @Test fun firstTriggerTurnsOnAndTakesOwnership() {
        val d = StateMachine.reduce(s(), TriggerEvent(TriggerSource.BLUETOOTH, true), off, 5)
        assertEquals(setOf(TriggerSource.BLUETOOTH), d.newState.activeTriggers)
        assertTrue(d.newState.ownedByApp)
        assertTrue(d.actions.contains(HotspotAction.TurnOn))
        assertTrue(d.actions.contains(HotspotAction.CancelOffTimer))
    }

    @Test fun secondTriggerDoesNotTurnOnAgain() {
        val d = StateMachine.reduce(
            s(TriggerSource.BLUETOOTH, owned = true),
            TriggerEvent(TriggerSource.CHARGER, true), on, 5)
        assertEquals(setOf(TriggerSource.BLUETOOTH, TriggerSource.CHARGER), d.newState.activeTriggers)
        assertTrue(HotspotAction.TurnOn !in d.actions)
    }

    @Test fun oneOfTwoTriggersClearingDoesNotStartTimer() {
        val d = StateMachine.reduce(
            AutoHotspotState(setOf(TriggerSource.BLUETOOTH, TriggerSource.CHARGER), true),
            TriggerEvent(TriggerSource.CHARGER, false), on, 5)
        assertEquals(setOf(TriggerSource.BLUETOOTH), d.newState.activeTriggers)
        assertTrue(d.actions.none { it is HotspotAction.StartOffTimer })
    }

    @Test fun lastTriggerClearingStartsOffTimerWhenOwned() {
        val d = StateMachine.reduce(
            s(TriggerSource.BLUETOOTH, owned = true),
            TriggerEvent(TriggerSource.BLUETOOTH, false), on, 5)
        assertTrue(d.newState.activeTriggers.isEmpty())
        assertTrue(d.actions.contains(HotspotAction.StartOffTimer(5)))
    }

    @Test fun lastTriggerClearingDoesNothingWhenNotOwned() {
        val d = StateMachine.reduce(
            AutoHotspotState(setOf(TriggerSource.BLUETOOTH), ownedByApp = false),
            TriggerEvent(TriggerSource.BLUETOOTH, false), on, 5)
        assertTrue(d.actions.none { it is HotspotAction.StartOffTimer })
    }

    @Test fun offTimerFiresTurnOffWhenStillEmptyAndOwned() {
        val d = StateMachine.onOffTimerFired(AutoHotspotState(emptySet(), true))
        assertTrue(d.actions.contains(HotspotAction.TurnOff))
        assertTrue(!d.newState.ownedByApp)
    }

    @Test fun offTimerNoopWhenTriggerReAppeared() {
        val d = StateMachine.onOffTimerFired(AutoHotspotState(setOf(TriggerSource.CHARGER), true))
        assertTrue(HotspotAction.TurnOff !in d.actions)
        assertTrue(d.newState.ownedByApp)
    }

    @Test fun triggerOnWhileHotspotAlreadyOnByUserDoesNotTakeOwnership() {
        val d = StateMachine.reduce(s(), TriggerEvent(TriggerSource.BLUETOOTH, true), on, 5)
        assertTrue(!d.newState.ownedByApp)
        assertTrue(HotspotAction.TurnOn !in d.actions)
    }
}
