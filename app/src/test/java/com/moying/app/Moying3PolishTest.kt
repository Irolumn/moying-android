package com.moying.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Moying3PolishTest {

    @Test
    fun sourceCreditFormatterSanitizesContentFileAndQueryUrls() {
        assertEquals(
            "本地片单 · anime.m3u",
            SourceCreditFormatter.formatForDisplay("content://com.android.externalstorage.documents/document/primary%3ADownload%2Fanime.m3u"),
        )
        assertEquals(
            "本地文件 · demo.mp4",
            SourceCreditFormatter.formatForDisplay("file:///storage/emulated/0/Movies/demo.mp4"),
        )
        assertEquals(
            "网络片源 · api.example.com",
            SourceCreditFormatter.formatForDisplay("https://www.api.example.com/vod/list?token=secret123&uid=99"),
        )
        assertEquals(
            "测试源 · example.org",
            SourceCreditFormatter.formatForDisplay("http://example.org/sub.json?key=abc", sourceName = "测试源"),
        )
        assertEquals(
            "Blender Open Movies",
            SourceCreditFormatter.formatForDisplay("Blender Open Movies"),
        )
    }

    @Test
    fun posterBadgePolicyFiltersBoilerplateAndPreservesHighValueSignals() {
        assertEquals("", PosterBadgePolicy.displayPosterStatus("可直接播放"))
        assertEquals("", PosterBadgePolicy.displayPosterStatus("HD"))
        assertEquals("", PosterBadgePolicy.displayPosterStatus("正片"))
        assertEquals("更新至18集", PosterBadgePolicy.displayPosterStatus("更新至18集"))
        assertEquals("4K HDR", PosterBadgePolicy.displayPosterStatus("4K HDR"))

        assertEquals("", PosterBadgePolicy.displayPosterScore("0.0"))
        assertEquals("", PosterBadgePolicy.displayPosterScore("0"))
        assertEquals("8.9", PosterBadgePolicy.displayPosterScore("8.9"))
    }

    @Test
    fun resolveHistoryDisplayStateAlignsWatchedBadgeAndProgressBar() {
        val midSeriesWatched = WatchHistory(
            movieId = "m1",
            episode = 3,
            positionMillis = 2_380_000L,
            durationMillis = 2_400_000L,
            watchedAt = 1L,
        )
        val midState = resolveHistoryDisplayState(midSeriesWatched, totalEpisodes = 24)
        assertTrue(midState.episodeFinished)
        assertFalse(midState.seriesFinished)
        assertEquals("本集已看完", midState.badgeText)
        assertEquals(1f, midState.visualProgress, 0.0001f)

        val finalWatched = midSeriesWatched.copy(episode = 24)
        val finalState = resolveHistoryDisplayState(finalWatched, totalEpisodes = 24)
        assertTrue(finalState.seriesFinished)
        assertEquals("已看完", finalState.badgeText)
        assertEquals(1f, finalState.visualProgress, 0.0001f)

        val inProgress = midSeriesWatched.copy(positionMillis = 1_200_000L)
        val midProgress = resolveHistoryDisplayState(inProgress, totalEpisodes = 24)
        assertFalse(midProgress.episodeFinished)
        assertNull(midProgress.badgeText)
        assertEquals(0.5f, midProgress.visualProgress, 0.01f)
    }

    @Test
    fun opticalLensGeometryRestoresVivid3dRefractionAndRestingEdgeDispersion() {
        val density = 3f
        val barHeightPx = 64f * density
        val defaultTabs = resolveOpticalLensGeometry(
            style = CatalogGlassStyle.BOTTOM_TABS,
            minDimensionPx = barHeightPx,
            density = density,
            tuning = GlassTuning.Default,
            panelExpansion = 1f,
            sliderScale = 1f,
            pressure = 0f,
            selectionLens = true,
        )
        // 默认 64dp 底栏完整保留 24dp 厚玻璃透镜与 30.8dp（44dp * 0.70）原版立体折射位移
        assertEquals(24f * density, defaultTabs.lensHeightPx, 0.5f)
        assertEquals(
            Theme.GlassTuning.MaxRefraction.value * GlassTuning.Default.refraction * density,
            defaultTabs.refractionAmountPx,
            0.5f,
        )
        assertEquals(14f * density, defaultTabs.capsuleRefractionPx, 0.5f)

        // 极窄小控件上仍安全限幅不越中轴撕裂
        val tiny = resolveOpticalLensGeometry(
            style = CatalogGlassStyle.OSHIN_CONTROL,
            minDimensionPx = 20f * density,
            density = density,
            tuning = GlassTuning(refraction = 1f),
        )
        assertTrue(tiny.lensHeightPx <= 20f * density * 0.44f + 0.5f)
        assertTrue(tiny.refractionAmountPx <= tiny.lensHeightPx * 2.10f + 0.5f)

        // 恢复静息态克制边缘棱镜微光，按压时随压力增强
        val restTabsDisp = resolveOpticalDispersion(CatalogGlassStyle.BOTTOM_TABS, pressure = 0f, capsuleStrength = Theme.BottomTabsGlass.RestLensStrength)
        val pressedTabsDisp = resolveOpticalDispersion(CatalogGlassStyle.BOTTOM_TABS, pressure = 0.8f, capsuleStrength = 0.8f)
        assertTrue(restTabsDisp > 0.08f && pressedTabsDisp > restTabsDisp)
        assertTrue(resolveOpticalDispersion(CatalogGlassStyle.SCROLL, pressure = 0f) > 0.08f)
        assertTrue(resolveOpticalDispersion(CatalogGlassStyle.OSHIN_CONTROL, pressure = 0f) > 0.10f)
        assertTrue(resolveOpticalDispersion(CatalogGlassStyle.SLIDER_THUMB, pressure = 0f) > 0.5f)
    }

    @Test
    fun portraitDrawerVerticalInsetsStaySpaciousUnderImeWithoutDoublePadding() {
        // 正常关闭键盘：锚定在控制栏正下方，底部避让悬浮导航栏
        val closed = computePortraitDrawerVerticalInsets(
            totalHeightDp = 840f,
            topInsetDp = 36f,
            controlsBottomDp = 376f,
            navBottomPaddingDp = 96f,
            imeBottomDp = 0f,
        )
        assertEquals(382f, closed.topPaddingDp, 0.5f)
        assertEquals(104f, closed.bottomPaddingDp, 0.5f)
        assertEquals(354f, 840f - closed.topPaddingDp - closed.bottomPaddingDp, 1f)

        // 弹出 320dp 软键盘：底部仅避让键盘（绝不叠加 96dp 底栏），顶缘自动上移保障 >= 360dp 充裕输入区
        val imeOpen = computePortraitDrawerVerticalInsets(
            totalHeightDp = 840f,
            topInsetDp = 36f,
            controlsBottomDp = 376f,
            navBottomPaddingDp = 96f,
            imeBottomDp = 320f,
        )
        assertEquals(328f, imeOpen.bottomPaddingDp, 0.5f)
        val openHeight = 840f - imeOpen.topPaddingDp - imeOpen.bottomPaddingDp
        assertTrue("Drawer height under keyboard should stay spacious (>= 320dp), was $openHeight", openHeight >= 320f)
        assertTrue("Drawer top must stay below status bar", imeOpen.topPaddingDp >= 44f)

        // 小屏 660dp 弹出 300dp 键盘：同样保证无挤压折叠，顶部安全落于状态栏下方
        val compactIme = computePortraitDrawerVerticalInsets(
            totalHeightDp = 660f,
            topInsetDp = 28f,
            controlsBottomDp = 350f,
            navBottomPaddingDp = 96f,
            imeBottomDp = 300f,
        )
        assertEquals(36f, compactIme.topPaddingDp, 0.5f)
        assertEquals(308f, compactIme.bottomPaddingDp, 0.5f)
        val compactHeight = 660f - compactIme.topPaddingDp - compactIme.bottomPaddingDp
        assertTrue("Compact screen drawer height under keyboard should remain >= 300dp, was $compactHeight", compactHeight >= 300f)
    }

    @Test
    fun hapticThrottleChannelsAreIndependent() {
        val throttle = HapticThrottleState()
        assertTrue(throttle.tryAcquire(channel = 0, nowMillis = 1_000L, minimumIntervalMillis = 45L))
        // Immediate detent/confirm on different channels must never be swallowed by prior tap.
        assertTrue(throttle.tryAcquire(channel = 1, nowMillis = 1_002L, minimumIntervalMillis = 55L))
        assertTrue(throttle.tryAcquire(channel = 2, nowMillis = 1_004L, minimumIntervalMillis = 70L))
        // Same channel within window is properly throttled.
        assertFalse(throttle.tryAcquire(channel = 0, nowMillis = 1_020L, minimumIntervalMillis = 45L))
        assertTrue(throttle.tryAcquire(channel = 0, nowMillis = 1_050L, minimumIntervalMillis = 45L))
    }

    @Test
    fun posterColorExtractorDominantClusterResistsOutlierPixel() {
        val deepTeal = (0xFF shl 24) or (0x1C shl 16) or (0x8A shl 8) or 0x99
        val neonRedOutlier = (0xFF shl 24) or (0xFF shl 16) or (0x10 shl 8) or 0x10
        val pixels = IntArray(40) { if (it == 0) neonRedOutlier else deepTeal }
        val dominant = PosterColorExtractor.extractDominantColorFromArgb(pixels)
        assertNotNull(dominant)
        assertTrue("Dominant cluster should remain teal (blue+green > red)", dominant!!.blue > dominant.red && dominant.green > dominant.red)
    }

    @Test
    fun danmakuClockScalesWithPlaybackSpeedAndKeepsStableLanes() {
        assertEquals(11_000L, DanmakuPlaybackClock.advancePosition(10_000L, 500L, playbackSpeed = 2f))
        assertEquals(10_250L, DanmakuPlaybackClock.advancePosition(10_000L, 500L, playbackSpeed = 0.5f))

        val lanes = DanmakuLaneState()
        val edges = FloatArray(6) { -Float.MAX_VALUE }
        val firstLane = lanes.assignScrollLane(itemKey = 42L, preferredLane = 2, laneCount = 6, itemLeftX = 500f, laneRightEdges = edges)
        assertEquals(2, firstLane)
        // Even if lane 2 later appears occupied on a subsequent frame, the in-flight item keeps lane 2 and never jumps rows.
        edges[2] = 900f
        val stableLane = lanes.assignScrollLane(itemKey = 42L, preferredLane = 2, laneCount = 6, itemLeftX = 480f, laneRightEdges = edges)
        assertEquals(2, stableLane)
        // A brand-new item whose left edge overlaps lane 2 moves to lane 3 instead.
        val nextLane = lanes.assignScrollLane(itemKey = 99L, preferredLane = 2, laneCount = 6, itemLeftX = 480f, laneRightEdges = edges)
        assertEquals(3, nextLane)
    }

    @Test
    fun heroTransitionMultiSlotAnchorsIsolateHeroAndGridArtworkAndRadii() {
        val state = HeroTransitionState()
        val movie = Movie(
            id = "m-hero",
            title = "测试电影",
            category = "电影",
            year = "2026",
            region = "中国",
            genres = "科幻",
            score = "8.8",
            status = "全12集",
            poster = "https://img/poster.jpg",
            backdrop = "https://img/backdrop.jpg",
            synopsis = "",
            episodeCount = 12,
            durationMillis = 2_400_000L,
        )
        val heroRect = Rect(16f, 120f, 396f, 300f)
        val gridRect = Rect(16f, 420f, 130f, 590f)
        val stageRect = Rect(0f, 36f, 412f, 268f)

        state.recordAnchor(movie.id, heroRect, slot = "hero", artwork = movie.backdrop, cornerRadius = 24.dp)
        state.recordAnchor(movie.id, gridRect, slot = "grid", artwork = movie.poster, cornerRadius = 18.dp)
        state.updateVideoStageBounds(stageRect)

        // 点击续播 Hero 卡：保留横版 backdrop 与 24dp 圆角，且只隐藏 hero 槽位不误隐 grid 卡片
        state.selectNextSlot("hero")
        assertTrue(state.launchOpen(movie, stageRect, reducedMotion = false, targetCornerRadius = 0.dp))
        val openFlight = requireNotNull(state.activeFlight)
        assertEquals("hero", openFlight.slot)
        assertEquals(movie.backdrop, openFlight.poster)
        assertEquals(24.dp, openFlight.fromRadius)
        assertEquals(heroRect, openFlight.from)
        assertTrue(state.isHidingAnchor(movie.id, slot = "hero"))
        assertFalse(state.isHidingAnchor(movie.id, slot = "grid"))
        state.finish(openFlight.id)

        // 返回时准确飞回刚才的 hero 槽位
        assertTrue(state.launchClose(movie, reducedMotion = false))
        val closeFlight = requireNotNull(state.activeFlight)
        assertEquals("hero", closeFlight.slot)
        assertEquals(24.dp, closeFlight.toRadius)
        assertEquals(heroRect, closeFlight.to)
        state.finish(closeFlight.id)

        // 当 hero 槽位离屏注销后，优雅回落到存活的 grid 槽位
        state.clearAnchor(movie.id, slot = "hero")
        assertTrue(state.launchClose(movie, reducedMotion = false))
        val fallbackClose = requireNotNull(state.activeFlight)
        assertEquals("grid", fallbackClose.slot)
        assertEquals(movie.poster, fallbackClose.poster)
        assertEquals(18.dp, fallbackClose.toRadius)
    }

    @Test
    fun flagshipTwoTabArchitectureMiniPlayerAndSearchDockGeometry() {
        // 1. 底部导航精简为 2 页浏览结构（首页 | 片库），播放舞台独立解耦
        assertEquals(listOf("首页", "片库"), Theme.PagerMotion.PageNames)
        assertEquals(2, Theme.PagerMotion.PageCount)
        assertEquals(0, Theme.PagerMotion.HomePage)
        assertEquals(1, Theme.PagerMotion.HistoryPage)

        // 2. 迷你播控胶囊可见性门控
        assertTrue(
            shouldShowMiniPlayer(
                playerOpen = false,
                fullscreen = false,
                inPipMode = false,
                imeVisible = false,
                dismissed = false,
                hasActiveSession = true,
            ),
        )
        assertFalse(shouldShowMiniPlayer(playerOpen = true, fullscreen = false, inPipMode = false, imeVisible = false, dismissed = false, hasActiveSession = true))
        assertFalse(shouldShowMiniPlayer(playerOpen = false, fullscreen = true, inPipMode = false, imeVisible = false, dismissed = false, hasActiveSession = true))
        assertFalse(shouldShowMiniPlayer(playerOpen = false, fullscreen = false, inPipMode = true, imeVisible = false, dismissed = false, hasActiveSession = true))
        assertFalse(shouldShowMiniPlayer(playerOpen = false, fullscreen = false, inPipMode = false, imeVisible = true, dismissed = false, hasActiveSession = true))
        assertFalse(shouldShowMiniPlayer(playerOpen = false, fullscreen = false, inPipMode = false, imeVisible = false, dismissed = true, hasActiveSession = true))
        assertFalse(shouldShowMiniPlayer(playerOpen = false, fullscreen = false, inPipMode = false, imeVisible = false, dismissed = false, hasActiveSession = false))

        // 3. 首页/片库底部留白在迷你播控出现时精确追加安全距（手机底栏与平板侧轨均适配）
        val phoneWithoutMini = resolveBottomDockPaddingDp(showTabletRail = false, navBarBottomDp = 24f, navigationContentPaddingDp = 112f, miniPlayerVisible = false)
        val phoneWithMini = resolveBottomDockPaddingDp(showTabletRail = false, navBarBottomDp = 24f, navigationContentPaddingDp = 112f, miniPlayerVisible = true)
        assertEquals(112f, phoneWithoutMini, 0.1f)
        assertEquals(112f + MiniPlayerCapsuleHeight.value + MiniPlayerDockGap.value, phoneWithMini, 0.1f)

        val tabletWithoutMini = resolveBottomDockPaddingDp(showTabletRail = true, navBarBottomDp = 20f, navigationContentPaddingDp = 112f, miniPlayerVisible = false)
        val tabletWithMini = resolveBottomDockPaddingDp(showTabletRail = true, navBarBottomDp = 20f, navigationContentPaddingDp = 112f, miniPlayerVisible = true)
        assertEquals(36f, tabletWithoutMini, 0.1f)
        assertEquals(36f + MiniPlayerCapsuleHeight.value + MiniPlayerDockGap.value, tabletWithMini, 0.1f)

        // 4. 从底栏右侧悬浮搜索圆钮触发搜索时，搜索条目标纵坐标自动上移至顶部安全区（避让软键盘）；从顶栏触发则贴近锚点
        val fromBottomSearchCircle = resolveSearchBarTopPx(
            anchorCenterY = 2180f,
            barHeight = 140f,
            containerHeight = 2400f,
            topMarginPx = 24f,
        )
        assertEquals(24f, fromBottomSearchCircle, 0.1f)

        val fromTopToolbar = resolveSearchBarTopPx(
            anchorCenterY = 180f,
            barHeight = 140f,
            containerHeight = 2400f,
            topMarginPx = 24f,
        )
        assertEquals(110f, fromTopToolbar, 0.1f)
    }
}
