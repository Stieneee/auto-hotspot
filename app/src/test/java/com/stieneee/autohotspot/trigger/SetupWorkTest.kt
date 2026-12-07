package com.stieneee.autohotspot.trigger

import com.stieneee.autohotspot.privilege.SetupOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class SetupWorkTest {
    @Test fun recoversThenSettlesThenSetsUpThenRefreshesWhenDue() = runTest {
        val calls = mutableListOf<String>()
        SetupWork.run(
            { calls += "recover"; false },
            { calls += "settle"; false },
            { calls += "setup"; SetupOutcome.Ready },
            { true },
            { calls += "refresh" },
        )
        assertEquals(listOf("recover", "settle", "setup", "refresh"), calls)
    }

    @Test fun afterPairingRunSkipsTheSettleStep() = runTest {
        val calls = mutableListOf<String>()
        SetupWork.run(
            { calls += "recover"; false },
            { calls += "settle"; false },
            { calls += "setup"; SetupOutcome.Ready },
            { true },
            { calls += "refresh" },
            afterPairing = true,
        )
        assertEquals(listOf("recover", "setup", "refresh"), calls)
    }

    @Test fun noRefreshWhenNotReadyOrNotDue() = runTest {
        var refreshed = 0
        SetupWork.run({ false }, { false }, { SetupOutcome.WaitingForKnownWifi }, { true }, { refreshed++ })
        SetupWork.run({ false }, { false }, { SetupOutcome.Ready }, { false }, { refreshed++ })
        assertEquals(0, refreshed)
    }

    @Test fun setUpFailureDoesNotThrow() = runTest {
        val calls = mutableListOf<String>()
        SetupWork.run({ calls += "recover"; true }, { calls += "settle"; true }, { SetupOutcome.Failed("x") }, { true }, { error("must not run") })
        assertEquals(listOf("recover", "settle"), calls)
    }

    @Test fun readyWithAnOwnedIdleHotspotRunsTheOffTimerNow() = runTest {
        var ranNow = 0
        SetupWork.run(
            { false }, { false }, { SetupOutcome.Ready }, { false }, { },
            offTimerDue = { true },
            runOffTimerNow = { ranNow++ },
        )
        assertEquals(1, ranNow)
    }

    @Test fun offTimerIsNotRunNowWhenNotReadyOrNotDue() = runTest {
        var ranNow = 0
        SetupWork.run(
            { false }, { false }, { SetupOutcome.Failed("x") }, { false }, { },
            offTimerDue = { true },
            runOffTimerNow = { ranNow++ },
        )
        SetupWork.run(
            { false }, { false }, { SetupOutcome.Ready }, { false }, { },
            offTimerDue = { false },
            runOffTimerNow = { ranNow++ },
        )
        assertEquals(0, ranNow)
    }

    @Test fun offTimerIsNotRunNowWhileLoopbackIsBlocked() = runTest {
        var ranNow = 0
        SetupWork.run(
            { false }, { false }, { SetupOutcome.Ready }, { false }, { },
            offTimerDue = { true },
            loopbackBlocked = { true },
            runOffTimerNow = { ranNow++ },
        )
        assertEquals(0, ranNow)
    }

    @Test fun recoveryOnlyRunSwitchesOffAndDoesNothingElse() = runTest {
        val calls = mutableListOf<String>()
        SetupWork.recoverOnly({ calls += "recover"; true }, { ignoreGrace -> calls += "settle:$ignoreGrace"; true })
        assertEquals(listOf("recover", "settle:true"), calls)
    }

    @Test fun normalRunHonoursTheGracePeriod() = runTest {
        // The normal run's settle takes no flag: it is the default, grace-honouring settle.
        val calls = mutableListOf<String>()
        SetupWork.run({ calls += "recover"; false }, { calls += "settle"; false }, { SetupOutcome.Ready }, { false }, { })
        assertEquals(listOf("recover", "settle"), calls)
    }
}
