package com.stieneee.autohotspot.privilege

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupAdbTest {
    @Test fun exactLoopbackPropertyIsApplied() {
        assertTrue(listenerPropertyApplied("tcp:localhost:5555\n"))
    }

    @Test fun anythingElseIsNotApplied() {
        for (out in listOf("", "\n", "tcp:5555", "tcp:localhost:5555,tcp:5555")) {
            assertFalse(out, listenerPropertyApplied(out))
        }
    }
}
