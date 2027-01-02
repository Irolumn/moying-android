package com.moying.app

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MomoRhythmTest {
    @Test fun followUpSurvivesRepeatedSchedulingButOnlyPlaysOnce() {
        for (level in MomoActivityLevel.entries) {
            val rhythm = MomoRhythm()
            assertEquals(level.initialDelayRangeMs, rhythm.delayRange(level))
            assertFalse(rhythm.beginBeat())
            rhythm.queueFollowUp()
            repeat(3) { assertEquals(1_400L..2_800L, rhythm.delayRange(level)) }
            assertTrue(rhythm.beginBeat())
            assertEquals(level.idleCooldownRangeMs, rhythm.delayRange(level))
            assertFalse(rhythm.beginBeat())
        }
    }

    @Test fun interruptionDropsFollowUpWithoutRestartingFirstBeat() {
        val rhythm = MomoRhythm()
        val level = MomoActivityLevel.LIVELY
        rhythm.interrupt()
        assertEquals(level.initialDelayRangeMs, rhythm.delayRange(level))
        rhythm.beginBeat()
        rhythm.queueFollowUp()
        rhythm.interrupt()
        assertEquals(level.idleCooldownRangeMs, rhythm.delayRange(level))
        assertFalse(rhythm.beginBeat())
    }

    @Test fun climbKeepsBothContactFramesAndSkipsTheLongHold() {
        val last = MomoPetAction.CLIMB.frameCount - 1
        assertEquals(0, momoClimbFrames.first())
        assertEquals(last, momoClimbFrames.last())
        assertTrue(momoClimbFrames.zipWithNext().all { (a, b) -> a < b })
        assertTrue((0..9).all { it in momoClimbFrames })
        assertTrue(momoClimbFrames.none { it in 10..14 })
    }

    @Test fun wobbleReturnsUprightAfterMovingBothWays() {
        val count = MomoPetAction.SURPRISE.frameCount
        val tilts = List(count) { momoReactionTilt(it, count) }
        assertEquals(0f, tilts.first(), 0f)
        assertEquals(0f, tilts.last(), 0f)
        assertTrue(tilts.any { it > 3f } && tilts.any { it < -3f })
        assertTrue(tilts.all { abs(it) <= 7.5f })
    }

    @Test fun volumePreservingScaleAndDragPendulumStayBoundedAndSettleToRest() {
        for (impulse in MomoBounceImpulse.entries) {
            val (sx, sy) = momoVolumePreservingScale(impulse.targetScaleY)
            assertEquals(1f, sx * sy, 0.02f)
            assertTrue(sx in 0.89f..1.14f && sy in 0.88f..1.10f)
        }
        val pendulum = MomoDragPendulum()
        pendulum.injectDragDx(40f)
        val firstAngle = pendulum.step(1f / 60f)
        assertTrue("Dragging right should trail body backward (negative tilt)", firstAngle < -0.5f)
        var maxSeen = abs(firstAngle)
        repeat(240) {
            val a = pendulum.step(1f / 60f)
            maxSeen = maxOf(maxSeen, abs(a))
        }
        assertTrue("Pendulum angle must stay bounded", maxSeen <= 17.01f)
        assertEquals("Pendulum must settle back upright when drag stops", 0f, pendulum.angleDeg, 0.05f)
    }
}
