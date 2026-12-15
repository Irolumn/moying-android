package com.moying.app

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsuleMotionTest {
    private val source = Rect(208f, 20f, 336f, 68f)
    private val card = Rect(12f, 86f, 348f, 644f)
    private val search = Rect(230f, 20f, 278f, 68f)
    private val field = Rect(12f, 20f, 290f, 68f)

    @Test fun panelGrowsOutOfButtonAndCornersSettleLater() {
        val open = CapsuleTransition(CapsuleFrame.Closed, opening = true, search = false)
        val start = open.at(0f).popupBounds(source, card, 28f, 1f)
        assertEquals(source, start.drop)
        assertTrue(source.contains(start.surface.center))
        assertEquals(1f, open.at(65f).roundness, .001f)
        assertTrue(open.at(65f).growth > .3f)
        assertTrue(open.at(65f).glyph == 0f)
        val peak = open.at(240f).popupBounds(source, card, 28f, 1f)
        assertTrue(peak.surface.width > card.width && peak.surface.width < card.width * 1.04f)
        val settled = open.at(450f).popupBounds(source, card, 28f, 1f)
        assertEquals(card, settled.surface)
        assertTrue(card.contains(settled.drop.center))
        assertEquals(28f, settled.radius, .001f)
    }

    @Test fun contentFitsChangingCornersWithoutCoveringTitle() {
        val open = CapsuleTransition(CapsuleFrame.Closed, opening = true, search = false)
        for (target in listOf(card, Rect(12f, 86f, 348f, 246f))) {
            for (ms in 0..450 step 5) {
                val bounds = open.at(ms.toFloat()).popupBounds(source, target, 28f, 1f)
                val scale = bounds.contentScale(target.width, target.height, 28f)
                val dx = (bounds.surface.width - scale * target.width) / 2f
                val dy = (bounds.surface.height - scale * target.height) / 2f
                val inset = (bounds.radius - 28f * scale).coerceAtLeast(0f) * .29289f
                assertTrue(minOf(dx, dy) >= inset - .001f)
                if (ms == 450) assertEquals(1f, scale, .001f)
            }
        }
    }

    @Test fun popupReturnHasIndependentDropletAndEndsAtExactSource() {
        val close = CapsuleTransition(CapsuleFrame.Open, opening = false, search = false)
        assertEquals(0f, close.at(105f).content, .001f)
        val mid = close.at(176f)
        val shape = mid.popupBounds(source, card, 28f, 1f)
        assertTrue(mid.lift > .9f && mid.join > 0f)
        assertTrue(shape.drop.center.y < shape.surface.center.y)
        val end = close.at(500f)
        assertEquals(CapsuleFrame.Closed, end)
        assertEquals(source, end.popupBounds(source, card, 28f, 1f).drop)
    }

    @Test fun searchReleasesSlotThenExpandsAlongTheBarAndReturnsWithSwell() {
        val open = CapsuleTransition(CapsuleFrame.Closed, true, true)
        assertEquals(0f, open.at(40f).growth, 0f)
        assertTrue(open.at(40f).slot > 0f)
        assertEquals(0f, open.at(40f).glyph, 0f)
        assertEquals(0f, open.at(50f).content, 0f)
        for (ms in 0..450 step 5) {
            val rect = open.at(ms.toFloat()).searchBounds(search, field, 1f)
            assertEquals(field.center.y, rect.center.y, .001f)
            assertTrue(rect.height < 54f)
        }
        assertEquals(field, open.at(450f).searchBounds(search, field, 1f))
        val back = CapsuleTransition(CapsuleFrame.Open, false, true)
        assertEquals(0f, back.at(41f).content, .001f)
        assertTrue(back.at(205f).growth < .07f)
        assertTrue(back.at(360f).swell > .9f)
        assertEquals(search, back.at(550f).searchBounds(search, field, 1f))
    }

    @Test fun rapidReversalsStartAtPresentedFrameAndStayWithinBounds() {
        for (bar in listOf(true, false)) {
            var pose = CapsuleFrame.Closed
            repeat(12) { i ->
                val move = CapsuleTransition(pose, i % 2 == 0, bar)
                assertEquals(pose, move.at(0f))
                for (ms in 1..move.duration step 5) {
                    val sample = move.at(ms.toFloat())
                    assertTrue(sample.growth in -.04f..1.04f)
                    assertTrue(sample.content in 0f..1f && sample.glyph in 0f..1f)
                    val small = sample.popupBounds(search, Rect(0f, 0f, 64f, 36f), 28f, 1f)
                    assertTrue(!small.surface.isEmpty && !small.drop.isEmpty)
                }
                pose = move.at(100f + i * 7f)
            }
        }
    }
}
