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

    @Test fun panelGrowsContinuouslyOutOfExactButtonWithoutDetachedDroplet() {
        val open = CapsuleTransition(CapsuleFrame.Closed, opening = true, search = false)
        val start = open.at(0f).popupBounds(source, card, 28f, 1f)
        assertEquals(source, start.surface)
        assertEquals(source, start.drop)
        assertEquals(24f, start.radius, .001f)
        assertTrue(open.at(80f).growth > .25f)
        assertEquals(0f, open.at(80f).glyph, .001f)
        for (ms in 0..open.duration step 10) {
            val bounds = open.at(ms.toFloat()).popupBounds(source, card, 28f, 1f)
            // 单体连续玻璃形变：不分裂出悬浮孤点或葫芦凸起
            assertEquals(bounds.surface, bounds.drop)
            assertTrue(bounds.radius <= minOf(bounds.surface.width, bounds.surface.height) * .5f + .001f)
        }
        val settled = open.at(open.duration.toFloat()).popupBounds(source, card, 28f, 1f)
        assertEquals(card, settled.surface)
        assertEquals(28f, settled.radius, .001f)
    }

    @Test fun contentFitsChangingCornersWithoutCoveringTitle() {
        val open = CapsuleTransition(CapsuleFrame.Closed, opening = true, search = false)
        for (target in listOf(card, Rect(12f, 86f, 348f, 246f))) {
            for (ms in 0..open.duration step 5) {
                val bounds = open.at(ms.toFloat()).popupBounds(source, target, 28f, 1f)
                val scale = bounds.contentScale(target.width, target.height, 28f)
                val dx = (bounds.surface.width - scale * target.width) / 2f
                val dy = (bounds.surface.height - scale * target.height) / 2f
                val inset = (bounds.radius - 28f * scale).coerceAtLeast(0f) * .29289f
                assertTrue(minOf(dx, dy) >= inset - .001f)
                if (ms == open.duration) assertEquals(1f, scale, .001f)
            }
        }
    }

    @Test fun popupReturnKeepsContentVisibleWhileShrinkingAndLandsOnExactSource() {
        val close = CapsuleTransition(CapsuleFrame.Open, opening = false, search = false)
        // 关闭初段内容随玻璃同步缩小渐隐，不再提前 400ms 变成空壳
        assertTrue(close.at(80f).content > .25f)
        val mid = close.at(160f)
        val shape = mid.popupBounds(source, card, 28f, 1f)
        assertEquals(shape.surface, shape.drop)
        assertTrue(shape.surface.width < card.width && shape.surface.width > source.width * .9f)
        val end = close.at(close.duration.toFloat())
        assertEquals(CapsuleFrame.Closed, end)
        assertEquals(source, end.popupBounds(source, card, 28f, 1f).surface)
        assertEquals(1f, end.glyph, .001f)
    }

    @Test fun searchExpandsAlongTheBarImmediatelyAndReturnsSmoothly() {
        val open = CapsuleTransition(CapsuleFrame.Closed, true, true)
        assertTrue(open.at(40f).growth > 0f)
        assertTrue(open.at(40f).slot > 0f)
        assertEquals(0f, open.at(65f).glyph, .001f)
        for (ms in 0..open.duration step 5) {
            val rect = open.at(ms.toFloat()).searchBounds(search, field, 1f)
            assertEquals(field.center.y, rect.center.y, .001f)
            assertTrue(rect.height < 54f)
        }
        assertEquals(field, open.at(open.duration.toFloat()).searchBounds(search, field, 1f))
        val back = CapsuleTransition(CapsuleFrame.Open, false, true)
        // 搜索关闭时内容柔和淡出，不再 40ms 瞬间消失留空胶囊
        assertTrue(back.at(50f).content > .5f)
        assertEquals(0f, back.at(135f).content, .001f)
        assertTrue(back.at(245f).swell > .3f)
        assertEquals(search, back.at(back.duration.toFloat()).searchBounds(search, field, 1f))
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
                pose = move.at(90f + i * 7f)
            }
        }
    }
}
