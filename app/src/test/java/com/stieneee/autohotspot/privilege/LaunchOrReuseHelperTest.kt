package com.stieneee.autohotspot.privilege

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchOrReuseHelperTest {
    private val calls = mutableListOf<String>()

    @Test fun reusesAnsweringHelperWithoutRotatingOrLaunching() = runTest {
        val r = launchOrReuseHelper(
            helperAnswers = { true },
            rotateToken = { calls += "rotate" },
            launch = { calls += "launch"; Result.success(Unit) },
        )
        assertEquals(LaunchResult.Ok, r)
        assertTrue(calls.isEmpty())
    }

    @Test fun rotatesThenLaunchesWhenNoHelperAnswers() = runTest {
        val r = launchOrReuseHelper(
            helperAnswers = { false },
            rotateToken = { calls += "rotate" },
            launch = { calls += "launch"; Result.success(Unit) },
        )
        assertEquals(LaunchResult.Ok, r)
        assertEquals(listOf("rotate", "launch"), calls)
    }

    @Test fun launchFailureIsReportedAndTokenWasStillRotated() = runTest {
        val r = launchOrReuseHelper(
            helperAnswers = { false },
            rotateToken = { calls += "rotate" },
            launch = { Result.failure(RuntimeException("x")) },
        )
        assertEquals(LaunchResult.Failed("x"), r)
        assertEquals(listOf("rotate"), calls)
    }
}
