package com.stieneee.autohotspot.core

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The on-device log contained runs like three identical "Ready — daemon armed" entries stamped in
 * the same second (concurrent arm attempts each logging their own outcome). They carry no extra
 * information and consume the 200-entry budget that the user reviews.
 */
class ActivityLogDedupeTest {

    private fun armed(atMillis: Long) =
        ActivityEvent(atMillis, ActivityEventType.ARM, "Ready — daemon armed")

    @Test fun collapsesIdenticalEntryRepeatedWithinWindow() {
        val log = ActivityLogReducer.append(listOf(armed(1_000)), armed(1_400))
        assertEquals(listOf(armed(1_000)), log)
    }

    @Test fun keepsIdenticalEntryOnceWindowHasPassed() {
        val later = armed(1_000 + ActivityLogReducer.DEDUPE_WINDOW_MS + 1)
        val log = ActivityLogReducer.append(listOf(armed(1_000)), later)
        assertEquals(listOf(armed(1_000), later), log)
    }

    @Test fun keepsEntryAtExactWindowBoundary() {
        val boundary = armed(1_000 + ActivityLogReducer.DEDUPE_WINDOW_MS)
        val log = ActivityLogReducer.append(listOf(armed(1_000)), boundary)
        assertEquals(listOf(armed(1_000), boundary), log)
    }

    @Test fun keepsDifferentMessageOfSameTypeWithinWindow() {
        val other = ActivityEvent(1_200, ActivityEventType.ARM, "Needs Wireless debugging")
        val log = ActivityLogReducer.append(listOf(armed(1_000)), other)
        assertEquals(listOf(armed(1_000), other), log)
    }

    @Test fun keepsSameMessageOfDifferentTypeWithinWindow() {
        val other = ActivityEvent(1_200, ActivityEventType.SYSTEM, "Ready — daemon armed")
        val log = ActivityLogReducer.append(listOf(armed(1_000)), other)
        assertEquals(listOf(armed(1_000), other), log)
    }

    @Test fun onlyComparesAgainstTheMostRecentEntry() {
        // An identical message that is not adjacent is a genuine later occurrence, not a repeat.
        val between = ActivityEvent(1_100, ActivityEventType.TRIGGER, "Bluetooth connected")
        val again = armed(1_200)
        val log = ActivityLogReducer.append(listOf(armed(1_000), between), again)
        assertEquals(listOf(armed(1_000), between, again), log)
    }

    @Test fun collapsingDoesNotGrowLogPastCap() {
        var log = emptyList<ActivityEvent>()
        for (i in 1..ActivityLogReducer.MAX_EVENTS) {
            log = ActivityLogReducer.append(log, ActivityEvent(i.toLong() * 10_000, ActivityEventType.SYSTEM, "e$i"))
        }
        val dup = log.last()
        assertEquals(log, ActivityLogReducer.append(log, dup.copy(epochMillis = dup.epochMillis + 1)))
    }
}
