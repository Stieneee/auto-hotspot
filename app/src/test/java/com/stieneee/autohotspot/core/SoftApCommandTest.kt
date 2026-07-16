package com.stieneee.autohotspot.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SoftApCommandTest {
    @Test fun buildsWpa2StartCommandWithBand() {
        val cmd = SoftApCommand.start(SoftApConfig("MyCar", "secret123", "5"))
        assertEquals(
            listOf("cmd", "wifi", "start-softap", "MyCar", "wpa2", "secret123", "-b", "5"),
            cmd)
    }
    @Test fun buildsOpenStartCommandWhenNoPassword() {
        val cmd = SoftApCommand.start(SoftApConfig("MyCar", "", "2"))
        assertEquals(listOf("cmd", "wifi", "start-softap", "MyCar", "open", "-b", "2"), cmd)
    }
    @Test fun stopCommand() {
        assertEquals(listOf("cmd", "wifi", "stop-softap"), SoftApCommand.stop())
    }
}
