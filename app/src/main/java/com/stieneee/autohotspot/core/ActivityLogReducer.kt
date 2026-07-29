package com.stieneee.autohotspot.core

/** Pure, clock-free append logic for the activity log. Storage order is chronological (oldest first). */
object ActivityLogReducer {
    const val MAX_EVENTS = 200

    /**
     * How close together two IDENTICAL entries must be to be treated as one event reported twice.
     * Sized for the observed case: concurrent arm attempts (e.g. the UI auto-arming while a trigger
     * self-arms) each log their own outcome within the same second.
     */
    const val DEDUPE_WINDOW_MS = 5_000L

    /**
     * Append [event] to the end and trim to the last [MAX_EVENTS], dropping the oldest.
     *
     * An event identical to the immediately preceding one (same type AND message) that lands within
     * [DEDUPE_WINDOW_MS] is dropped: it is the same occurrence reported by two racing callers, and
     * keeping it would only crowd out older history. Only the LAST entry is compared, so a genuine
     * later recurrence — anything with another event in between, or outside the window — is kept.
     */
    fun append(existing: List<ActivityEvent>, event: ActivityEvent): List<ActivityEvent> {
        if (isRepeatOfLast(existing, event)) return existing
        return (existing + event).takeLast(MAX_EVENTS)
    }

    private fun isRepeatOfLast(existing: List<ActivityEvent>, event: ActivityEvent): Boolean {
        val last = existing.lastOrNull() ?: return false
        return last.type == event.type &&
            last.message == event.message &&
            event.epochMillis - last.epochMillis in 0 until DEDUPE_WINDOW_MS
    }
}
