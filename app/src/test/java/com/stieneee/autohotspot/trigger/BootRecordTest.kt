package com.stieneee.autohotspot.trigger

import com.stieneee.autohotspot.core.PrivilegeState
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BootRecordTest {
    private val text = "Device restarted — setting up again on known Wi-Fi"

    private suspend fun record(last: Int?, boot: Int): Pair<List<String>, List<Int>> {
        val logs = mutableListOf<String>()
        val saved = mutableListOf<Int>()
        recordBootIfReal({ PrivilegeState(lastSeenBootCount = last) }, { boot }, { saved += it }, { logs += it })
        return logs to saved
    }

    @Test fun realBootLogsOnceAndSavesBootCount() = runTest {
        val (logs, saved) = record(2, 3)
        assertEquals(listOf(text), logs)
        assertEquals(listOf(3), saved)
    }

    @Test fun redeliveredBroadcastLogsNothingAndSavesNothing() = runTest {
        val (logs, saved) = record(3, 3)
        assertTrue(logs.isEmpty())
        assertTrue(saved.isEmpty())
    }

    @Test fun firstEverBootIsReal() = runTest {
        val (logs, saved) = record(null, 1)
        assertEquals(listOf(text), logs)
        assertEquals(listOf(1), saved)
    }
}
