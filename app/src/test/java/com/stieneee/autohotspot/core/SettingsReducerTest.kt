package com.stieneee.autohotspot.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsReducerTest {
    @Test fun updatesActiveTriggersInsideState() {
        val s = AppSettings()
        val out = SettingsReducer.withActiveTriggers(s, setOf(TriggerSource.CHARGER))
        assertEquals(setOf(TriggerSource.CHARGER), out.state.activeTriggers)
    }
    @Test fun updatesOwnership() {
        val out = SettingsReducer.withOwnership(AppSettings(), true)
        assertEquals(true, out.state.ownedByApp)
    }
}
