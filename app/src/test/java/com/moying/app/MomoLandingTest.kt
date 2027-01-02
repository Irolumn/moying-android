package com.moying.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MomoLandingTest {
    private val top = 80f
    private val sprite = 128f

    @Test fun jumpsTouchBothLedgesContinuouslyEvenWithNoOverheadClearance() {
        val high = top + 0.56f * sprite
        val from = Offset(100f, high)
        for (y in listOf(high, top + 0.62f * sprite, 950f)) {
            val to = Offset(420f, y)
            fun arc(t: Float) = evaluateMomoJumpArc(from, to, t, top, sprite)
            assertEquals(from, arc(-0.1f))
            assertEquals(from, arc(0f))
            assertEquals(to, arc(1f))
            assertEquals(to, arc(1.1f))
            for (i in 0..100) {
                val t = i / 100f
                val sample = arc(t)
                assertEquals(high + (y - high) * t * t, sample.y, 0.001f)
                assertTrue(sample.y >= high)
                val reversed = evaluateMomoJumpArc(to, from, 1f - t, top, sprite)
                assertEquals(sample.y, reversed.y, 0.001f)
                assertEquals(sample.x, reversed.x, 0.001f)
            }
        }
    }

    @Test fun longJumpsLimitExtraHeightAndKeepConstantGravityThroughTheApex() {
        val from = Offset(40f, 480f)
        val across = Offset(1100f, from.y)
        val levelPeak = evaluateMomoJumpArc(from, across, 0.5f, top, sprite)
        assertEquals(from.y - sprite * 0.60f, levelPeak.y, 0.001f)
        val down = Offset(46f, 1860f)
        fun y(i: Int) = evaluateMomoJumpArc(from, down, i / 100f, top, sprite).y
        val acceleration = y(2) - 2f * y(1) + y(0)
        assertTrue(acceleration > 0f)
        for (i in 1 until 100) {
            assertEquals(acceleration, y(i + 1) - 2f * y(i) + y(i - 1), 0.002f)
        }
        val lift = from.y - (0..100).minOf { y(it) }
        assertTrue(lift in sprite * 0.20f..sprite * 0.25f)
    }

    @Test fun walkMatchesFootContactsAndLimitsDistanceInsteadOfFastForwarding() {
        val right = momoWalkPlan(40f, 118f, sprite, 16)
        assertEquals(1_350, right.durationMs)
        for (i in 0..3) {
            val t = i / 3f
            assertEquals(40f + 26f * i, right.xAt(t), 0.001f)
            assertEquals((8 * i) % 16, right.frameAt(t))
        }
        val left = momoWalkPlan(600f, 0f, sprite, 16)
        assertEquals(3_600, left.durationMs)
        assertEquals(600f - 8f * 26f, left.xAt(1f), 0.001f)
        assertEquals(0, left.frameAt(1f))
        val fallback = momoWalkPlan(50f, 18f, sprite, WALK_FRAMES)
        assertEquals(900, fallback.durationMs)
        assertEquals(4, fallback.frameAt(0.5f))
        assertEquals(18f, fallback.xAt(1f), 0.001f)
    }

    @Test fun landingRangeRespectsParentClipAndSkipsAnUnusableRetreatTarget() {
        val viewport = Rect(0f, top, 600f, 1400f)
        val card = MomoLedgeSnapshot(
            id = "partially-visible",
            pageId = MOMO_PAGE_HOME,
            kind = MomoLedgeKind.CARD,
            unclippedBounds = Rect(20f, 300f, 580f, 600f),
            visibleBounds = Rect(200f, 300f, 530f, 600f),
            cornerRadiusPx = 20f,
            allowPeekBehind = true,
            isFixed = false,
        )
        val range = requireNotNull(momoPatrolRange(card, viewport, sprite))
        assertEquals(200f + sprite * 0.24f, range.start, 0.001f)
        assertEquals(530f - sprite * 0.24f, range.endInclusive, 0.001f)
        val clipped = card.copy(id = "clipped", isFixed = true, visibleBounds = Rect(20f, 350f, 580f, 600f))
        assertNull(momoPatrolRange(clipped, viewport, sprite))
        val retreat = pickMomoSafeRetreatLedge(null, Offset(50f, 900f), listOf(clipped, card), viewport, sprite)
        assertEquals(card to range.start, retreat)
    }
}
