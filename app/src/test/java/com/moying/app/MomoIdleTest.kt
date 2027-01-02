package com.moying.app

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class MomoIdleTest {
    @Test fun anIdleMomentSeparatesGesturesAndHeartStaysAnActualResponse() {
        for (mood in MomoTimeMood.entries) {
            val beats = MomoIdleBeats(Random(45 + mood.ordinal))
            val seen = mutableSetOf<MomoPetAction>()
            var previous: MomoPetAction? = null
            var rested = false
            repeat(80) {
                val action = beats.next(mood, MomoActivityLevel.LIVELY, false)
                if (action == MomoPetAction.IDLE) rested = true
                else {
                    assertTrue(rested)
                    assertNotEquals(previous, action)
                    assertNotEquals(MomoPetAction.HEART, action)
                    previous = action
                    rested = false
                    seen.add(action)
                }
            }
            assertTrue(MomoPetAction.CURIOUS in seen)
            if (mood == MomoTimeMood.MEALTIME) assertTrue(MomoPetAction.POPCORN in seen)
            if (mood == MomoTimeMood.LATE_NIGHT) {
                assertTrue(MomoPetAction.STRETCH in seen)
                assertFalse(MomoPetAction.WAVE in seen)
            }
        }
    }

    @Test fun briefBlinkAndConsecutiveResponsesStayRelaxed() {
        val beats = MomoIdleBeats(Random(2))
        assertEquals(150L, (6..8).sumOf { beats.frameMillis(MomoPetAction.IDLE, it) })
        beats.reacted(MomoPetAction.CURIOUS)
        val actions = List(4) { beats.next(MomoTimeMood.DAYTIME, MomoActivityLevel.LIVELY, cinema = true) }
        assertEquals(listOf(MomoPetAction.IDLE, MomoPetAction.IDLE, MomoPetAction.POPCORN, MomoPetAction.IDLE), actions)
    }

    @Test fun liftingKeepsTheSwayPhaseInsteadOfRestartingIt() {
        assertEquals(0, liftedMomoFrame(0, 0))
        assertEquals(1, liftedMomoFrame(10, 1))
        for (frame in 1..10) {
            assertEquals(frame, liftedMomoFrame(frame, 0))
            assertEquals(liftedMomoFrame(liftedMomoFrame(frame, 1), 1), liftedMomoFrame(frame, 2))
        }
    }
}
