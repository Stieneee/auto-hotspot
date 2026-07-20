package com.stieneee.autohotspot.core

/**
 * Dependency-free line serialization so the whole activity log can be persisted as ONE string.
 *
 * Wire format per event: `"$epochMillis|${type.name}|$message"`. The message is [sanitize]d first so
 * neither the field delimiter (`|`) nor a line break (`\n`/`\r`) can appear in it and break framing.
 * Decoding splits on only the FIRST two `|` (limit = 3), so the message is taken verbatim regardless
 * of its content — though after sanitize it never contains a `|` anyway.
 */
object ActivityLogCodec {

    /** Replace framing-breaking characters (`\n`, `\r`, `|`) in a message with a single space. */
    private fun sanitize(message: String): String =
        message.map { c -> if (c == '\n' || c == '\r' || c == '|') ' ' else c }.joinToString("")

    fun encode(e: ActivityEvent): String = "${e.epochMillis}|${e.type.name}|${sanitize(e.message)}"

    /** Parse a single line, returning null on any malformed input (bad field count/epoch/type). */
    fun decode(line: String): ActivityEvent? = runCatching {
        val parts = line.split("|", limit = 3)
        if (parts.size != 3) return null
        ActivityEvent(
            epochMillis = parts[0].toLong(),
            type = ActivityEventType.valueOf(parts[1]),
            message = parts[2],
        )
    }.getOrNull()

    fun encodeAll(events: List<ActivityEvent>): String = events.joinToString("\n") { encode(it) }

    fun decodeAll(text: String): List<ActivityEvent> =
        text.split("\n").filter { it.isNotBlank() }.mapNotNull { decode(it) }
}
