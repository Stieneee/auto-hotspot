package com.stieneee.autohotspot.privilege

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HelperLaunchCommandTest {
    private val pkg = "com.stieneee.autohotspot"
    private val token = "c2VjcmV0LXRva2Vu"
    private val cmd = helperLaunchCommand(pkg, dexBase64 = "ZGV4Cg==", token = token)

    @Test fun allowlistCommandIsDefinedOnce() =
        assertEquals("dumpsys deviceidle whitelist +$pkg", backgroundAllowlistCommand(pkg))

    @Test fun allowlistIsReassertedBeforeTheHelperStarts() {
        val allow = cmd.indexOf(backgroundAllowlistCommand(pkg))
        assertTrue("allowlist command missing", allow >= 0)
        assertTrue("allowlist must come before app_process", allow < cmd.indexOf("app_process"))
    }

    @Test fun allowlistIsSeparatedSoItsFailureNeverStopsTheLaunch() =
        assertTrue(cmd.startsWith("${backgroundAllowlistCommand(pkg)} >/dev/null 2>&1; "))

    @Test fun isOneShellCommandLine() {
        assertFalse(cmd.contains('\n'))
        assertFalse(cmd.contains('\r'))
    }

    @Test fun stillEndsByKeepingTheStreamOpen() = assertTrue(cmd.endsWith("& sleep 1"))

    @Test fun tokenIsStillTheFirstProgramArgument() {
        val m = Regex("""app_process /system/bin (\S+) (\S+)""").find(cmd)
        assertNotNull(m)
        assertEquals("com.stieneee.autohotspot.daemon.DaemonMain", m!!.groupValues[1])
        assertEquals(token, m.groupValues[2])
    }
}
