package com.stieneee.autohotspot.trigger

import org.junit.Assert.assertEquals
import org.junit.Test

class OffTimerAlarmKindTest {
    @Test fun api30NeedsNoPermissionAndIsExact() {
        assertEquals(AlarmKind.EXACT, offTimerAlarmKind(sdkInt = 30, canScheduleExact = false))
    }

    @Test fun api33WithPermissionIsExact() {
        assertEquals(AlarmKind.EXACT, offTimerAlarmKind(sdkInt = 33, canScheduleExact = true))
    }

    @Test fun api33WithoutPermissionIsInexact() {
        assertEquals(AlarmKind.INEXACT, offTimerAlarmKind(sdkInt = 33, canScheduleExact = false))
    }
}
