package com.moying.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test fun colorOs17CollapseIsCriticallyDampedMonotonicWithZeroOvershootPastAnchor() {
        for (searchMode in listOf(false, true)) {
            val close = CapsuleTransition(CapsuleFrame.Open, opening = false, search = searchMode)
            var previousGrowth = 1.001f
            for (ms in 0..close.duration step 2) {
                val frame = close.at(ms.toFloat())
                assertTrue(
                    "Collapse must never overshoot past anchor (search=$searchMode, ms=$ms, growth=${frame.growth})",
                    frame.growth >= 0f,
                )
                assertTrue(
                    "Collapse growth must decrease monotonically (search=$searchMode, ms=$ms, prev=$previousGrowth, cur=${frame.growth})",
                    frame.growth <= previousGrowth + 1e-4f,
                )
                previousGrowth = frame.growth
            }
            assertEquals(0f, close.at(close.duration.toFloat()).growth, 1e-5f)
        }
    }

    @Test fun multiSlotCapsuleAnchorsIsolateHomeAndLibraryPagerPages() {
        val state = CapsulePanelState()
        val viewport = Size(1240f, 2772f)
        state.updateViewportSize(viewport)

        // 用户切到片库页：首页设置按钮已随 HorizontalPager 移到左屏外，片库设置按钮在屏内右上角。
        val offscreenHomeSettings = Rect(-224f, 152f, -80f, 296f)
        val visibleLibrarySettings = Rect(1016f, 195f, 1184f, 363f)
        state.recordAnchor(HomePanel.APPEARANCE, offscreenHomeSettings, slot = CapsuleAnchorSlots.HomeHeader)
        state.recordAnchor(HomePanel.APPEARANCE, visibleLibrarySettings, slot = CapsuleAnchorSlots.LibraryHeader)

        // 即使显式或通用方式打开设置，也绝不能落到离屏首页锚点，必须精准锁定片库按钮并只隐藏片库按钮。
        state.open(HomePanel.APPEARANCE, slot = CapsuleAnchorSlots.LibraryHeader)
        assertEquals(CapsuleAnchorSlots.LibraryHeader, state.activeSlot)
        assertEquals(visibleLibrarySettings, state.origin)
        assertTrue(state.isHidingAnchor(HomePanel.APPEARANCE, CapsuleAnchorSlots.LibraryHeader))
        assertFalse(state.isHidingAnchor(HomePanel.APPEARANCE, CapsuleAnchorSlots.HomeHeader))

        // 不带槽位打开时，视口守卫仍自动过滤左屏外首页锚点并命中屏内片库锚点。
        state.dismiss()
        state.presented = null
        state.activeSlot = null
        state.open(HomePanel.APPEARANCE)
        assertEquals(CapsuleAnchorSlots.LibraryHeader, state.activeSlot)
        assertEquals(visibleLibrarySettings, state.origin)

        // 切回首页：片库锚点移到右屏外，首页锚点回到屏内。
        val visibleHomeSettings = Rect(1048f, 152f, 1192f, 296f)
        val offscreenLibrarySettings = Rect(2256f, 195f, 2424f, 363f)
        state.recordAnchor(HomePanel.APPEARANCE, visibleHomeSettings, slot = CapsuleAnchorSlots.HomeHeader)
        state.recordAnchor(HomePanel.APPEARANCE, offscreenLibrarySettings, slot = CapsuleAnchorSlots.LibraryHeader)
        state.open(HomePanel.APPEARANCE, slot = CapsuleAnchorSlots.HomeHeader)
        assertEquals(CapsuleAnchorSlots.HomeHeader, state.activeSlot)
        assertEquals(visibleHomeSettings, state.origin)
        assertTrue(state.isHidingAnchor(HomePanel.APPEARANCE, CapsuleAnchorSlots.HomeHeader))
        assertFalse(state.isHidingAnchor(HomePanel.APPEARANCE, CapsuleAnchorSlots.LibraryHeader))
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

    @Test fun searchCornerRadiusMorphsContinuouslyBetweenThemeDockRadiusAndBarPill() {
        val dockBtn = Rect(918f, 2464f, 1110f, 2656f)
        val barH = 144f

        // 墨映周刊主题：底栏搜索钮为 5dp (15px) 圆角方块，展开/收回连续插值，杜绝末帧由圆突变成方角。
        assertEquals(15f, resolveSearchCornerRadiusPx(dockBtn, barH, dockRadiusPx = 15f, isBottomDock = true, growth = 0f), 1e-4f)
        assertEquals(43.5f, resolveSearchCornerRadiusPx(dockBtn, barH, dockRadiusPx = 15f, isBottomDock = true, growth = 0.5f), 1e-4f)
        assertEquals(72f, resolveSearchCornerRadiusPx(dockBtn, barH, dockRadiusPx = 15f, isBottomDock = true, growth = 1f), 1e-4f)

        // 液态玻璃主题：底栏搜索钮为正圆，自动钳制为短边一半。
        assertEquals(96f, resolveSearchCornerRadiusPx(dockBtn, barH, dockRadiusPx = 150f, isBottomDock = true, growth = 0f), 1e-4f)
        assertEquals(72f, resolveSearchCornerRadiusPx(dockBtn, barH, dockRadiusPx = 150f, isBottomDock = true, growth = 1f), 1e-4f)

        // 紧凑顶栏 / 平板侧轨触发钮本身为圆形，不受底栏方形主题圆角影响。
        assertEquals(96f, resolveSearchCornerRadiusPx(dockBtn, barH, dockRadiusPx = 15f, isBottomDock = false, growth = 0f), 1e-4f)
    }
}
