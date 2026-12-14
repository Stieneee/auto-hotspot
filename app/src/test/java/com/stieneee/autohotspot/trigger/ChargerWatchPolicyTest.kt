package com.stieneee.autohotspot.trigger

import com.stieneee.autohotspot.core.TriggerEvent
import com.stieneee.autohotspot.core.TriggerSource
import org.junit.Assert.assertEquals
import org.junit.Test

class ChargerWatchPolicyTest {
    private val on = TriggerEvent(TriggerSource.CHARGER, active = true)
    private val off = TriggerEvent(TriggerSource.CHARGER, active = false)

    private fun step(enabled: Boolean, active: Boolean, power: Power) =
        ChargerWatchPolicy.step(enabled = enabled, chargerActive = active, power = power)

    @Test fun disabledAndInactiveDoesNothingAndStopsWatching() {
        assertEquals(
            Power.entries.map { ChargerStep(null, NextCheck.None) },
            Power.entries.map { step(false, false, it) },
        )
    }

    @Test fun disabledWhileActiveClearsTheTriggerAndStopsWatching() {
        assertEquals(
            Power.entries.map { ChargerStep(off, NextCheck.None) },
            Power.entries.map { step(false, true, it) },
        )
    }

    @Test fun notChargingWaitsForCharging() {
        assertEquals(ChargerStep(null, NextCheck.WhenCharging), step(true, false, Power.NOT_CHARGING))
    }

    @Test fun cableChargingRechecksInTenMinutesWhileCharging() {
        assertEquals(ChargerStep(null, NextCheck.WhileCharging(10)), step(true, false, Power.CABLE))
    }

    @Test fun wirelessChargingActivatesAndPolls() {
        assertEquals(ChargerStep(on, NextCheck.Poll(3)), step(true, false, Power.WIRELESS))
    }

    @Test fun stillOnWirelessKeepsPolling() {
        assertEquals(ChargerStep(null, NextCheck.Poll(3)), step(true, true, Power.WIRELESS))
    }

    @Test fun movedToCableClearsAndRechecksWhileCharging() {
        assertEquals(ChargerStep(off, NextCheck.WhileCharging(10)), step(true, true, Power.CABLE))
    }

    @Test fun offTheChargerClearsAndWaitsForCharging() {
        assertEquals(ChargerStep(off, NextCheck.WhenCharging), step(true, true, Power.NOT_CHARGING))
    }

    @Test fun pluggedExtraMapsToPower() {
        // BatteryManager: AC = 1, USB = 2, WIRELESS = 4, DOCK = 8.
        assertEquals(
            listOf(Power.NOT_CHARGING, Power.CABLE, Power.CABLE, Power.WIRELESS, Power.CABLE),
            listOf(0, 1, 2, 4, 8).map(::powerFromPlugged),
        )
    }
}
