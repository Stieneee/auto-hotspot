package com.stieneee.autohotspot.privilege

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DaemonTokenTest {
    private fun tempFile() = File.createTempFile("daemon_token", null).also { it.delete(); it.deleteOnExit() }

    @Test fun rotateGivesFreshHexAndLaterReadsSeeIt() {
        val f = tempFile()
        val first = DaemonToken.readOrCreate(f)
        assertEquals(first, DaemonToken.readOrCreate(f))
        val rotated = DaemonToken.rotateIn(f)
        assertTrue(Regex("[0-9a-f]{32}").matches(rotated))
        assertNotEquals(first, rotated)
        assertEquals(rotated, DaemonToken.readOrCreate(f))
    }
}
