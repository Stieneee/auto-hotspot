package com.stieneee.autohotspot.core

/** Category of an operation-relevant event, used to group/label entries in the activity log. */
enum class ActivityEventType { TRIGGER, HOTSPOT, ARM, PAIRING, TIMER, SYSTEM }

/**
 * A single line in the activity log. Pure data: [epochMillis] is captured by the repository (so the
 * reducer/codec stay clock-free and unit-testable), [type] categorises the event, and [message] is a
 * short human-readable, single-line description.
 */
data class ActivityEvent(val epochMillis: Long, val type: ActivityEventType, val message: String)

/**
 * The label shown in the activity list. Display only: [ActivityEventType.ARM] is persisted by
 * name, so it keeps its name in storage and is shown as "setup".
 */
val ActivityEventType.label: String
    get() = if (this == ActivityEventType.ARM) "setup" else name.lowercase()
