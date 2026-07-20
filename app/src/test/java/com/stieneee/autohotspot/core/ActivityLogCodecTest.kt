package com.stieneee.autohotspot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivityLogCodecTest {

    @Test fun encodeDecodeRoundTripNormalEvent() {
        val e = ActivityEvent(1_700_000_000_000L, ActivityEventType.HOTSPOT, "Hotspot turned on")
        val decoded = ActivityLogCodec.decode(ActivityLogCodec.encode(e))
        assertEquals(e, decoded)
    }

    @Test fun sanitizesMessageWithPipeAndNewlines() {
        val e = ActivityEvent(
            42L, ActivityEventType.ARM, "Arm failed: a|b\nc\rd",
        )
        val line = ActivityLogCodec.encode(e)
        // The encoded line must contain exactly the two framing pipes and no line breaks.
        assertEquals(2, line.count { it == '|' })
        assertFalse(line.contains('\n'))
        assertFalse(line.contains('\r'))

        val decoded = ActivityLogCodec.decode(line)!!
        assertEquals(42L, decoded.epochMillis)
        assertEquals(ActivityEventType.ARM, decoded.type)
        // Sanitized to a single-line message with the offending chars replaced by spaces.
        assertEquals("Arm failed: a b c d", decoded.message)
    }

    @Test fun decodeMalformedReturnsNull() {
        assertNull(ActivityLogCodec.decode(""))
        assertNull(ActivityLogCodec.decode("only-two|fields"))
        assertNull(ActivityLogCodec.decode("notanumber|HOTSPOT|hi"))
        assertNull(ActivityLogCodec.decode("123|NOT_A_TYPE|hi"))
    }

    @Test fun decodeAllSkipsBlankAndGarbageLines() {
        val text = buildString {
            append(ActivityLogCodec.encode(ActivityEvent(1L, ActivityEventType.SYSTEM, "a")))
            append("\n\n")
            append("garbage-line")
            append("\n")
            append(ActivityLogCodec.encode(ActivityEvent(2L, ActivityEventType.TRIGGER, "b")))
            append("\n   \n")
        }
        val events = ActivityLogCodec.decodeAll(text)
        assertEquals(2, events.size)
        assertEquals("a", events[0].message)
        assertEquals("b", events[1].message)
    }

    @Test fun encodeAllDecodeAllRoundTripList() {
        val list = listOf(
            ActivityEvent(1L, ActivityEventType.TRIGGER, "Bluetooth connected"),
            ActivityEvent(2L, ActivityEventType.HOTSPOT, "Hotspot turned on"),
            ActivityEvent(3L, ActivityEventType.TIMER, "Off-timer started (5 min)"),
        )
        assertEquals(list, ActivityLogCodec.decodeAll(ActivityLogCodec.encodeAll(list)))
    }

    @Test fun emptyListEncodesToEmptyAndBack() {
        assertTrue(ActivityLogCodec.decodeAll(ActivityLogCodec.encodeAll(emptyList())).isEmpty())
    }
}
