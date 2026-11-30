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

    @Test fun recoveryOnlyRunSwitchesOffAndDoesNothingElse() = runTest {
        val calls = mutableListOf<String>()
        SetupWork.recoverOnly({ calls += "recover"; true }, { calls += "settle"; true })
        assertEquals(listOf("recover", "settle"), calls)
    }
}
