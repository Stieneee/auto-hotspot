package com.stieneee.autohotspot.trigger

import com.stieneee.autohotspot.core.AppSettings
import com.stieneee.autohotspot.core.AutoHotspotState
import com.stieneee.autohotspot.core.HotspotState
import com.stieneee.autohotspot.core.SoftApConfig
import com.stieneee.autohotspot.core.TriggerEvent
import com.stieneee.autohotspot.core.TriggerSource
import com.stieneee.autohotspot.privilege.Hotspot
import com.stieneee.autohotspot.privilege.HotspotResult
import com.stieneee.autohotspot.privilege.HotspotSessions
import com.stieneee.autohotspot.privilege.SessionResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Two trigger events close together must not read the same state and overwrite each other. */
class TriggerSerialisationTest {

    /** A session that takes a few seconds, like the real one. */
    private class SlowSessions(private val tookMs: Long = 3_000) : HotspotSessions {
        var count = 0
        private val hotspot = object : Hotspot {
            var on = false
            override suspend fun on(cfg: SoftApConfig): HotspotResult { on = true; return HotspotResult.Ok }
            override suspend fun off(): HotspotResult { on = false; return HotspotResult.Ok }
            override suspend fun status() = if (on) HotspotState.ON else HotspotState.OFF
        }
        override suspend fun <T> run(block: suspend (Hotspot) -> T): SessionResult<T> {
            count++
            delay(tookMs)
            return SessionResult.Done(block(hotspot))
        }
    }

    private var stored = AppSettings()
    private val sessions = SlowSessions()

    private suspend fun fire(source: TriggerSource, active: Boolean) {
        TriggerFlow.handleEvent(
            TriggerEvent(source, active),
            load = { stored },
            sessions = sessions,
            save = { s -> stored = stored.copy(state = s) },
        )
    }

    @Test fun twoTriggersCloseTogetherBothEndUpActiveAndOwned() = runTest {
        val a = launch { fire(TriggerSource.BLUETOOTH, true) }
        val b = launch { delay(500); fire(TriggerSource.CHARGER, true) }
        a.join(); b.join()
        assertEquals(setOf(TriggerSource.BLUETOOTH, TriggerSource.CHARGER), stored.state.activeTriggers)
        assertTrue(stored.state.ownedByApp)
        assertEquals(1, sessions.count)
    }

    @Test fun connectThenQuickDisconnectLeavesNoActiveTrigger() = runTest {
        val a = launch { fire(TriggerSource.BLUETOOTH, true) }
        val b = launch { delay(500); fire(TriggerSource.BLUETOOTH, false) }
        a.join(); b.join()
        assertEquals(emptySet<TriggerSource>(), stored.state.activeTriggers)
        assertTrue("the hotspot it switched on stays owned for the off-timer", stored.state.ownedByApp)
    }

    @Test fun offTimerWaitsForAnEventInProgress() = runTest {
        stored = AppSettings(state = AutoHotspotState(emptySet(), ownedByApp = true))
        val a = launch { fire(TriggerSource.BLUETOOTH, true) }
        val b = launch {
            delay(500)
            TriggerFlow.handleOffTimer(load = { stored }, sessions = sessions, save = { s -> stored = stored.copy(state = s) })
        }
        a.join(); b.join()
        // The connect landed first, so the timer finds an active trigger and leaves the hotspot on.
        assertEquals(setOf(TriggerSource.BLUETOOTH), stored.state.activeTriggers)
        assertTrue(stored.state.ownedByApp)
        assertEquals(1, sessions.count)
    }
}
