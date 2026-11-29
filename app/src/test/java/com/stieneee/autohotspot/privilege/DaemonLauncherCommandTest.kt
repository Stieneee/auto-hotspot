package com.stieneee.autohotspot.privilege

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DaemonLauncherCommandTest {
    private val cmd = DaemonLauncher.launchCommand("QUJD", "abc123")
    private val pkillArg = cmd.substringAfter("pkill -f ").substringBefore(";").trim()

    @Test fun pkillComesBeforeAppProcess() {
        assertTrue(cmd.indexOf("pkill") in 0 until cmd.indexOf("app_process"))
    }

    @Test fun pkillPatternCannotMatchItsOwnShell() {
        assertFalse(pkillArg.contains("com.stieneee.autohotspot.daemon.DaemonMain"))
        assertFalse(pkillArg.contains("DaemonMain"))
        // ...yet the regex still matches the real class name.
        assertTrue(Regex(pkillArg.trim('\'')).containsMatchIn("com.stieneee.autohotspot.daemon.DaemonMain abc"))
    }

    @Test fun launchStillEndsInBackgroundSleepAndPassesTokenFirst() {
        assertTrue(cmd.endsWith("& sleep 1"))
        assertTrue(cmd.contains("com.stieneee.autohotspot.daemon.DaemonMain abc123 "))
    }

    @Test fun isOneLine() {
        assertFalse(cmd.contains("\n"))
        assertEquals(1, cmd.lines().size)
    }
}
