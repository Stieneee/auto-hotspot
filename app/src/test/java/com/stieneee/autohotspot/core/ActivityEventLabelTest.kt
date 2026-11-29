package com.stieneee.autohotspot.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ActivityEventLabelTest {
    @Test fun setUpLinesAreLabelledSetup() = assertEquals("setup", ActivityEventType.ARM.label)

    @Test fun otherTypesUseTheirName() {
        assertEquals("trigger", ActivityEventType.TRIGGER.label)
        assertEquals("hotspot", ActivityEventType.HOTSPOT.label)
        assertEquals("pairing", ActivityEventType.PAIRING.label)
    }
}
