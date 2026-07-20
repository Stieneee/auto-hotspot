package com.stieneee.autohotspot.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ActivityLogReducerTest {

    private fun event(i: Int) = ActivityEvent(i.toLong(), ActivityEventType.SYSTEM, "e$i")

    @Test fun appendAddsToEnd() {
        val existing = listOf(event(1), event(2))
        val out = ActivityLogReducer.append(existing, event(3))
        assertEquals(listOf(event(1), event(2), event(3)), out)
    }

    @Test fun appendBeyondMaxKeepsLastMaxAndDropsOldest() {
        var log = emptyList<ActivityEvent>()
        val total = ActivityLogReducer.MAX_EVENTS + 50
        for (i in 1..total) log = ActivityLogReducer.append(log, event(i))

        assertEquals(ActivityLogReducer.MAX_EVENTS, log.size)
        // Oldest (event 1..50) dropped; newest kept, order preserved.
        assertEquals(event(total - ActivityLogReducer.MAX_EVENTS + 1), log.first())
        assertEquals(event(total), log.last())
    }

    @Test fun orderPreservedAtCapBoundary() {
        var log = emptyList<ActivityEvent>()
        for (i in 1..ActivityLogReducer.MAX_EVENTS) log = ActivityLogReducer.append(log, event(i))
        assertEquals(ActivityLogReducer.MAX_EVENTS, log.size)
        assertEquals(event(1), log.first())
        assertEquals(event(ActivityLogReducer.MAX_EVENTS), log.last())
    }
}
