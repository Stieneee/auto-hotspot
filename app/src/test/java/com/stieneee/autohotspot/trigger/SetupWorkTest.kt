package com.stieneee.autohotspot.trigger

import com.stieneee.autohotspot.privilege.SetupOutcome
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class SetupWorkTest {
    @Test fun recoversThenSetsUpThenRefreshesWhenDue() = runTest {
        val calls = mutableListOf<String>()
        SetupWork.run({ calls += "recover"; false }, { calls += "setup"; SetupOutcome.Ready }, { true }, { calls += "refresh" })
        assertEquals(listOf("recover", "setup", "refresh"), calls)
    }

    @Test fun noRefreshWhenNotReadyOrNotDue() = runTest {
        var refreshed = 0
        SetupWork.run({ false }, { SetupOutcome.WaitingForKnownWifi }, { true }, { refreshed++ })
        SetupWork.run({ false }, { SetupOutcome.Ready }, { false }, { refreshed++ })
        assertEquals(0, refreshed)
    }

    @Test fun setUpFailureDoesNotThrow() = runTest {
        SetupWork.run({ true }, { SetupOutcome.Failed("x") }, { true }, { error("must not run") })
    }
}
