package com.moying.app

import org.junit.Assert.*
import org.junit.Test

class PetScheduleTest {
    @Test fun cooldownSurvivesMidnightAndRejectsClockRollback() {
        val schedule = PetSchedule(1_000, 30, 3, "chat:7")
        assertNull(schedule.afterShowing("film:3", 900, 30))
        assertNull(schedule.afterShowing("film:3", 1_200_999, 31))
        assertEquals(1, schedule.afterShowing("film:3", 1_201_000, 31)?.count)
    }

    @Test fun capsThreeAndSkipsConsecutiveDuplicates() {
        val start = PetSchedule(0, -1, 0, "")
        val one = requireNotNull(start.afterShowing("chat:1", 100, 1))
        assertNull(one.afterShowing("chat:1", 1_200_100, 1))
        val two = requireNotNull(one.afterShowing("film:2", 1_200_100, 1))
        assertNull(two.afterShowing("chat:1", 2_400_100, 1))
        assertTrue(two.shown(2).isEmpty())
        val three = requireNotNull(two.afterShowing("chat:3", 2_400_100, 1))
        assertNull(three.afterShowing("film:4", 3_600_100, 1))
    }
}
