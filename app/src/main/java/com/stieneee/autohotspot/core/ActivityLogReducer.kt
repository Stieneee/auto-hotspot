package com.stieneee.autohotspot.core

/** Pure, clock-free append logic for the activity log. Storage order is chronological (oldest first). */
object ActivityLogReducer {
    const val MAX_EVENTS = 200

    /** Append [event] to the end and trim to the last [MAX_EVENTS], dropping the oldest. */
    fun append(existing: List<ActivityEvent>, event: ActivityEvent): List<ActivityEvent> =
        (existing + event).takeLast(MAX_EVENTS)
}
