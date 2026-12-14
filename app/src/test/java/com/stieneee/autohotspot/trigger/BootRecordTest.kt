package com.stieneee.autohotspot.trigger

import com.stieneee.autohotspot.core.AutoHotspotState
import com.stieneee.autohotspot.core.PrivilegeState
import com.stieneee.autohotspot.core.TriggerSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BootRecordTest {
    private val text = "Device restarted — setting up again on known Wi-Fi"

    private class Stores(var privilege: PrivilegeState, var trigger: AutoHotspotState = AutoHotspotState()) {
        val logs = mutableListOf<String>()
        var privilegeSaves = 0
        var triggerSaves = 0
    }

    private suspend fun record(stores: Stores, boot: Int): Stores {
        recordBootIfReal(
            current = { stores.privilege },
            bootCount = { boot },
            save = { t -> stores.privilegeSaves++; stores.privilege = t(stores.privilege) },
            saveTrigger = { t -> stores.triggerSaves++; stores.trigger = t(stores.trigger) },
            log = { stores.logs += it },
        )
        return stores
    }

    private suspend fun record(last: Int?, boot: Int): Stores =
        record(Stores(PrivilegeState(lastSeenBootCount = last)), boot)

    @Test fun realBootLogsOnceAndSavesBootCount() = runTest {
        val s = record(2, 3)
        assertEquals(listOf(text), s.logs)
        assertEquals(1, s.privilegeSaves)
        assertEquals(3, s.privilege.lastSeenBootCount)
    }

    @Test fun redeliveredBroadcastLogsNothingAndSavesNothing() = runTest {
        val s = record(3, 3)
        assertTrue(s.logs.isEmpty())
        assertEquals(0, s.privilegeSaves)
        assertEquals(0, s.triggerSaves)
    }

    @Test fun firstEverBootIsReal() = runTest {
        val s = record(null, 1)
        assertEquals(listOf(text), s.logs)
        assertEquals(1, s.privilege.lastSeenBootCount)
    }

    private val retrying = PrivilegeState(lastSeenBootCount = 2, offRetries = 3, lastOffFailure = "timed out")
    private val onCharger = AutoHotspotState(setOf(TriggerSource.CHARGER, TriggerSource.BLUETOOTH), ownedByApp = true)

    @Test fun realBootClearsTriggerStateAndRetryRecord() = runTest {
        // Alarms do not survive a reboot and the hotspot is off after one: nothing stale may remain.
        val s = record(Stores(retrying, onCharger), boot = 3)
        assertEquals(AutoHotspotState(activeTriggers = emptySet(), ownedByApp = false), s.trigger)
        assertEquals(0, s.privilege.offRetries)
        assertEquals(null, s.privilege.lastOffFailure)
        assertEquals(3, s.privilege.lastSeenBootCount)
    }

    @Test fun redeliveredBootBroadcastLeavesTriggerStateAlone() = runTest {
        val s = record(Stores(retrying, onCharger), boot = 2)
        assertEquals(onCharger, s.trigger)
        assertEquals(retrying, s.privilege)
        assertEquals(0, s.triggerSaves)
        assertEquals(0, s.privilegeSaves)
    }
}
