package com.stieneee.autohotspot.trigger

import com.stieneee.autohotspot.core.AppSettings
import com.stieneee.autohotspot.core.AutoHotspotState
import com.stieneee.autohotspot.core.TriggerEvent
import com.stieneee.autohotspot.core.TriggerSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class ChargerCheckTest {
    private val onCharger = AppSettings(state = AutoHotspotState(setOf(TriggerSource.CHARGER), ownedByApp = true))
    private val off = TriggerEvent(TriggerSource.CHARGER, active = false)
    private val shortPoll = NextCheck.Poll(ChargerWatchPolicy.WIRELESS_POLL_MINUTES)

    private class Run(
        val settings: AppSettings,
        val power: () -> Power,
        val failDispatch: Boolean = false,
        val stopped: Boolean = false,
    ) {
        val calls = mutableListOf<String>()
        suspend fun go() = runChargerCheck(
            decideAndDispatch = { decide ->
                val step = decide(settings)
                calls += "dispatch:${step.event}"
                if (failDispatch) throw IOException("storage")
                step
            },
            readPower = power,
            isStopped = { stopped },
            schedule = { calls += "schedule:$it" },
        )
    }

    @Test fun stoppedWorkerDoesNotScheduleASuccessor() = runTest {
        val r = Run(onCharger, { Power.NOT_CHARGING }, stopped = true)
        r.go()
        assertEquals(listOf("dispatch:$off"), r.calls)
    }

    @Test fun successorIsScheduledAfterTheDispatchCompletes() = runTest {
        val r = Run(onCharger, { Power.NOT_CHARGING })
        r.go()
        assertEquals(listOf("dispatch:$off", "schedule:${NextCheck.WhenCharging}"), r.calls)
    }

    @Test fun dispatchFailureFallsBackToAShortPoll() = runTest {
        // The charger-off did not land: the next look must come soon, not at the next charge.
        val r = Run(onCharger, { Power.NOT_CHARGING }, failDispatch = true)
        r.go()
        assertEquals(listOf("dispatch:$off", "schedule:$shortPoll"), r.calls)
    }

    @Test fun failureBeforeDecidingFallsBackToAShortPoll() = runTest {
        val r = Run(onCharger, { throw IllegalStateException("no battery intent") })
        r.go()
        assertEquals(listOf("schedule:$shortPoll"), r.calls)
    }

    @Test fun successUsesTheDecidedNextCheck() = runTest {
        val r = Run(AppSettings(), { Power.CABLE })
        r.go()
        assertEquals(listOf("dispatch:null", "schedule:${NextCheck.WhileCharging(10)}"), r.calls)
    }
}
