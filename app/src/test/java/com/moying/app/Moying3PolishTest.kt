package com.moying.app

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException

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

    @Test
    fun heroTransitionViewportGuardBlocksOffscreenPagerAnchorsAndTargetsCompactResume() {
        val state = HeroTransitionState()
        val viewport = Size(1080f, 2400f)
        state.updateViewportSize(viewport)
        val movie = Movie(
            id = "m-ghoul",
            title = "东京食尸鬼第二季",
            category = "动漫",
            year = "2015",
            region = "日本",
            genres = "热血",
            score = "8.7",
            status = "全12集",
            poster = "https://img/ghoul.jpg",
            backdrop = "",
            synopsis = "",
            episodeCount = 12,
            durationMillis = 1_466_000L,
        )
        val stageRect = Rect(0f, 96f, 1080f, 704f)
        state.updateVideoStageBounds(stageRect)

        // 右侧离屏片库页注册的 history 锚点（x = 1120..1280，完全位于屏幕右外侧）必须被视口守卫拦截，绝不能飞向右外侧！
        val offscreenRightHistory = Rect(1120f, 360f, 1280f, 580f)
        state.recordAnchor(movie.id, offscreenRightHistory, slot = "history", artwork = movie.poster, cornerRadius = 10.dp)
        assertFalse(isHeroAnchorVisibleInViewport(offscreenRightHistory, viewport))
        assertFalse(state.launchOpen(movie, stageRect, reducedMotion = false))
        assertFalse(state.launchClose(movie, reducedMotion = false))

        // 首页聚光灯下方的精简继续观看条（compact-resume）位于屏幕左侧可见区，展开与返回均精准锚定该小封面！
        val compactResumeThumb = Rect(86f, 940f, 206f, 1096f)
        state.recordAnchor(movie.id, compactResumeThumb, slot = "compact-resume", artwork = movie.poster, cornerRadius = 10.dp)
        assertTrue(isHeroAnchorVisibleInViewport(compactResumeThumb, viewport))

        state.selectNextSlot("compact-resume")
        assertTrue(state.launchOpen(movie, stageRect, reducedMotion = false))
        val openFlight = requireNotNull(state.activeFlight)
        assertEquals("compact-resume", openFlight.slot)
        assertEquals(compactResumeThumb, openFlight.from)
        state.finish(openFlight.id)

        assertTrue(state.launchClose(movie, reducedMotion = false))
        val closeFlight = requireNotNull(state.activeFlight)
        assertEquals("compact-resume", closeFlight.slot)
        assertEquals(compactResumeThumb, closeFlight.to)
    }

    @Test
    fun windowLayoutUnifiesPhoneFoldableTabletAndSplitScreenBreakpoints() {
        // 1. 手机竖屏（411×891）：Compact，底栏模式
        val phonePortrait = WindowLayout(411, 891, smallestWidthDp = 411)
        assertEquals(WindowWidthTier.COMPACT, phonePortrait.widthTier)
        assertFalse(phonePortrait.useTabletSideRail)
        assertFalse(phonePortrait.useSplitPlayerLayout)
        assertFalse(phonePortrait.useSideBySideHomeHero)
        assertEquals(0, phonePortrait.railOuterWidthDp)
        assertEquals(3, phonePortrait.posterColumnsFor(411f))

        // 2. 手机横屏（891×411）：高度 Compact 且 sw < 520，不误开平板侧轨与分栏，保持紧凑底栏 + 左右安全距
        val phoneLandscape = WindowLayout(891, 411, smallestWidthDp = 411)
        assertEquals(WindowHeightTier.COMPACT, phoneLandscape.heightTier)
        assertFalse(phoneLandscape.isLargeScreen)
        assertFalse(phoneLandscape.useTabletSideRail)
        assertFalse(phoneLandscape.useSplitPlayerLayout)

        // 3. 折叠屏展开态竖向（673×841）：启用悬浮侧轨，扣除 100dp 侧轨后净宽 573dp，自动规避挤压型并列头图与拥挤单排片库顶栏
        val foldableUnfolded = WindowLayout(673, 841, smallestWidthDp = 673)
        assertEquals(WindowWidthTier.MEDIUM, foldableUnfolded.widthTier)
        assertTrue(foldableUnfolded.isLargeScreen)
        assertTrue(foldableUnfolded.useTabletSideRail)
        assertEquals(100, foldableUnfolded.railOuterWidthDp)
        assertEquals(573, foldableUnfolded.contentWidthDp)
        assertFalse(foldableUnfolded.useSplitPlayerLayout)
        assertFalse(foldableUnfolded.useSideBySideHomeHero)
        assertFalse(foldableUnfolded.useCompactLibraryHeader)
        assertFalse(foldableUnfolded.useTwoColumnCards)
        assertEquals(3, foldableUnfolded.posterColumnsFor(573f))

        // 4. 竖屏平板（800×1280）：侧轨开启、内容净宽 700dp -> 启用 1.6:1 并列头图、单排片库顶栏与双列卡片，播放器保持竖向大画幅
        val portraitTablet = WindowLayout(800, 1280, smallestWidthDp = 800)
        assertEquals(WindowWidthTier.MEDIUM, portraitTablet.widthTier)
        assertTrue(portraitTablet.useTabletSideRail)
        assertEquals(700, portraitTablet.contentWidthDp)
        assertTrue(portraitTablet.useSideBySideHomeHero)
        assertTrue(portraitTablet.useCompactLibraryHeader)
        assertTrue(portraitTablet.useTwoColumnCards)
        assertFalse(portraitTablet.useSplitPlayerLayout)
        assertEquals(4, portraitTablet.posterColumnsFor(700f))

        // 5. 横屏大平板（1280×800）：Expanded，全功能侧轨 + 影院左右分栏播放 + 6 列海报墙
        val landscapeTablet = WindowLayout(1280, 800, smallestWidthDp = 800)
        assertEquals(WindowWidthTier.EXPANDED, landscapeTablet.widthTier)
        assertTrue(landscapeTablet.useTabletSideRail)
        assertTrue(landscapeTablet.useSplitPlayerLayout)
        assertTrue(landscapeTablet.useSideBySideHomeHero)
        assertTrue(landscapeTablet.useCompactLibraryHeader)
        assertTrue(landscapeTablet.useTwoColumnCards)
        assertFalse(landscapeTablet.useCompactRailSpacing)
        assertEquals(6, landscapeTablet.posterColumnsFor(1180f))

        // 6. 平板窄分屏半窗（390×800，设备 sw 仍是 800）：因当前窗口宽度 Compact，自动退回手机底栏
        val tabletNarrowSplit = WindowLayout(390, 800, smallestWidthDp = 800)
        assertEquals(WindowWidthTier.COMPACT, tabletNarrowSplit.widthTier)
        assertFalse(tabletNarrowSplit.isLargeScreen)
        assertFalse(tabletNarrowSplit.useTabletSideRail)
        assertFalse(tabletNarrowSplit.useSplitPlayerLayout)

        // 7. 浅高度横分屏（840×500）：启用侧轨紧凑间距模式防止裁切底部快捷钮
        val shallowSplit = WindowLayout(840, 500, smallestWidthDp = 600)
        assertTrue(shallowSplit.useTabletSideRail)
        assertTrue(shallowSplit.useCompactRailSpacing)
    }

    @Test
    fun capsulePanelPresentationDetentsPopoverKeyboardSafetyAndDragArbitration() {
        // 1. 呈现分级：手机区分 TOP_POPOVER（片源）与 BOTTOM_SHEET（设置）；平板统一 CENTERED_DIALOG；搜索独立 SEARCH_BAR
        assertEquals(CapsulePresentationMode.TOP_POPOVER, resolveCapsulePresentationMode(HomePanel.SOURCES, widePanel = false))
        assertEquals(CapsulePresentationMode.BOTTOM_SHEET, resolveCapsulePresentationMode(HomePanel.APPEARANCE, widePanel = false))
        assertEquals(CapsulePresentationMode.CENTERED_DIALOG, resolveCapsulePresentationMode(HomePanel.SOURCES, widePanel = true))
        assertEquals(CapsulePresentationMode.CENTERED_DIALOG, resolveCapsulePresentationMode(HomePanel.APPEARANCE, widePanel = true))
        assertEquals(CapsulePresentationMode.SEARCH_BAR, resolveCapsulePresentationMode(HomePanel.SEARCH, widePanel = false))
        assertEquals(CapsulePresentationMode.SEARCH_BAR, resolveCapsulePresentationMode(HomePanel.SEARCH, widePanel = true))

        // 2. 顶部就近 Popover 排版：正常态紧贴锚点下方；键盘压缩高度时平滑上移但不越出容器顶部
        val normalPopover = resolveTopPopoverLayout(
            anchorBottomPx = 150f,
            containerHeightPx = 2200f,
            gapPx = 30f,
            maxPanelPx = 1800f,
            minReadablePx = 660f,
        )
        assertEquals(180f, normalPopover.topPx, 0.5f)
        assertEquals(1800f, normalPopover.maxHeightPx, 0.5f)

        val imeCrampedPopover = resolveTopPopoverLayout(
            anchorBottomPx = 150f,
            containerHeightPx = 720f,
            gapPx = 30f,
            maxPanelPx = 1800f,
            minReadablePx = 660f,
        )
        assertEquals(60f, imeCrampedPopover.topPx, 0.5f)
        assertEquals(660f, imeCrampedPopover.maxHeightPx, 0.5f)

        val tinyLandscapePopover = resolveTopPopoverLayout(
            anchorBottomPx = 150f,
            containerHeightPx = 420f,
            gapPx = 30f,
            maxPanelPx = 1800f,
            minReadablePx = 660f,
        )
        assertEquals(0f, tinyLandscapePopover.topPx, 0.5f)
        assertEquals(420f, tinyLandscapePopover.maxHeightPx, 0.5f)

        // 3. Bottom Sheet 两档高度（Medium 64% / Large 92%）与输入法弹起自动升档（>= 94%）
        assertEquals(1280, resolveBottomSheetHeightPx(2000f, SheetDetent.MEDIUM.heightFraction, imeVisible = false))
        assertEquals(1840, resolveBottomSheetHeightPx(2000f, SheetDetent.LARGE.heightFraction, imeVisible = false))
        assertEquals(1880, resolveBottomSheetHeightPx(2000f, SheetDetent.MEDIUM.heightFraction, imeVisible = true))

        // 4. Bottom Sheet 双向手势仲裁（Medium 上拉升 Large / 下滑关闭；Large 轻滑降 Medium / 快甩直关）
        assertEquals(
            SheetDragOutcome.SNAP_LARGE,
            resolveBottomSheetDragOutcome(
                currentDetent = SheetDetent.MEDIUM,
                dragDeltaPx = -220f,
                velocityY = -400f,
                sheetHeightPx = 1280f,
                dismissThresholdPx = 396f,
                expandThresholdPx = 192f,
                flickMinDistPx = 144f,
                flickVelThresholdPx = 2640f,
            ),
        )
        assertEquals(
            SheetDragOutcome.DISMISS,
            resolveBottomSheetDragOutcome(
                currentDetent = SheetDetent.MEDIUM,
                dragDeltaPx = 420f,
                velocityY = 600f,
                sheetHeightPx = 1280f,
                dismissThresholdPx = 396f,
                expandThresholdPx = 192f,
                flickMinDistPx = 144f,
                flickVelThresholdPx = 2640f,
            ),
        )
        assertEquals(
            SheetDragOutcome.SNAP_MEDIUM,
            resolveBottomSheetDragOutcome(
                currentDetent = SheetDetent.LARGE,
                dragDeltaPx = 240f,
                velocityY = 500f,
                sheetHeightPx = 1840f,
                dismissThresholdPx = 396f,
                expandThresholdPx = 192f,
                flickMinDistPx = 144f,
                flickVelThresholdPx = 2640f,
            ),
        )
        assertEquals(
            SheetDragOutcome.DISMISS,
            resolveBottomSheetDragOutcome(
                currentDetent = SheetDetent.LARGE,
                dragDeltaPx = 450f,
                velocityY = 4200f,
                sheetHeightPx = 1840f,
                dismissThresholdPx = 396f,
                expandThresholdPx = 192f,
                flickMinDistPx = 144f,
                flickVelThresholdPx = 2640f,
            ),
        )

        // 5. 顶部 Popover 向上推回锚点收起，向下轻拉不误关
        assertTrue(resolveTopPopoverDismiss(dragDeltaPx = -300f, velocityY = -200f, dismissThresholdPx = 264f, flickMinDistPx = 144f, flickVelThresholdPx = 2640f))
        assertTrue(resolveTopPopoverDismiss(dragDeltaPx = -160f, velocityY = -3000f, dismissThresholdPx = 264f, flickMinDistPx = 144f, flickVelThresholdPx = 2640f))
        assertFalse(resolveTopPopoverDismiss(dragDeltaPx = 320f, velocityY = 1200f, dismissThresholdPx = 264f, flickMinDistPx = 144f, flickVelThresholdPx = 2640f))
    }

    @Test
    fun heroFlightPoseBellShadowArcLiftCrossfadeAndMidFlightReversal() {
        val from = Rect(720f, 1400f, 1020f, 1850f)
        val to = Rect(0f, 96f, 1080f, 704f)

        // 1. 钟形投影与呼吸遮罩：起飞(0)与落地(1)严格为 0，空中中点(0.5)达到峰值，且对角线飞行带克制微弧上提
        val start = evaluateHeroFlightPose(from, to, fromRadiusDp = 18f, toRadiusDp = 0f, progress = 0f, opening = true, isDark = true)
        val mid = evaluateHeroFlightPose(from, to, fromRadiusDp = 18f, toRadiusDp = 0f, progress = 0.5f, opening = true, isDark = true)
        val end = evaluateHeroFlightPose(from, to, fromRadiusDp = 18f, toRadiusDp = 0f, progress = 1f, opening = true, isDark = true)
        assertEquals(0f, start.shadowElevationDp, 0.01f)
        assertEquals(0f, start.veilAlpha, 0.001f)
        assertEquals(0f, start.closingFrameAlpha, 0.001f)
        assertEquals(24f, mid.shadowElevationDp, 0.1f)
        assertTrue("Mid-flight arc should lift slightly above straight line", mid.rect.center.y < (from.center.y + to.center.y) * 0.5f)
        assertEquals(0f, end.shadowElevationDp, 0.01f)
        assertEquals(0f, end.veilAlpha, 0.001f)

        // 2. 退出回落时视频尾帧在前半程（0.06..0.50）丝滑交叉淡化为目标海报
        val closeStart = evaluateHeroFlightPose(to, from, fromRadiusDp = 0f, toRadiusDp = 18f, progress = 0.02f, opening = false, isDark = true)
        val closeQuarter = evaluateHeroFlightPose(to, from, fromRadiusDp = 0f, toRadiusDp = 18f, progress = 0.28f, opening = false, isDark = true)
        val closeMid = evaluateHeroFlightPose(to, from, fromRadiusDp = 0f, toRadiusDp = 18f, progress = 0.55f, opening = false, isDark = true)
        assertEquals(1f, closeStart.closingFrameAlpha, 0.01f)
        assertTrue(closeQuarter.closingFrameAlpha in 0.40f..0.60f)
        assertEquals(0f, closeMid.closingFrameAlpha, 0.01f)

        // 3. 中途打断无缝折返：打开飞行进行到一半时立即按返回，应从当前空中位置而非顶部舞台起飞，并保留实际入场图源
        val state = HeroTransitionState()
        state.updateViewportSize(Size(1080f, 2400f))
        val movie = Movie(
            id = "m-reverse",
            title = "中途折返测试",
            category = "电影",
            year = "2026",
            region = "中国",
            genres = "动作",
            score = "8.6",
            status = "HD",
            poster = "https://img/poster.jpg",
            backdrop = "https://img/backdrop.jpg",
            synopsis = "",
            episodeCount = 1,
            durationMillis = 7_200_000L,
        )
        state.recordAnchor(movie.id, from, slot = "hero", artwork = movie.backdrop, cornerRadius = 24.dp)
        state.updateVideoStageBounds(to)
        state.selectNextSlot("hero")
        assertTrue(state.launchOpen(movie, to, reducedMotion = false))
        assertEquals(movie.backdrop, state.openedArtworkFor(movie.id))

        val midAirRect = Rect(300f, 700f, 840f, 1180f)
        state.currentFlightRect = midAirRect
        state.currentFlightRadiusDp = 12f
        assertTrue(state.launchClose(movie, reducedMotion = false))
        val reverseFlight = requireNotNull(state.activeFlight)
        assertFalse(reverseFlight.opening)
        assertEquals(midAirRect, reverseFlight.from)
        assertEquals(12.dp, reverseFlight.fromRadius)
        assertEquals(from, reverseFlight.to)
    }

    @Test
    fun toastQueueDeduplicatesRefreshesPrioritizesUndoAndPreservesExitSnapshot() {
        val host = ToastHostState(maxQueued = 2)
        host.show("已加入收藏")
        val firstId = host.version
        assertEquals("已加入收藏", host.message)
        assertEquals(0, host.pendingCount)

        // 相同文案重复触发：刷新计时版本号，不堆叠冗余队列项
        host.show("已加入收藏")
        assertTrue(host.version > firstId)
        assertEquals(0, host.pendingCount)

        // 不同文案进入 FIFO 队列且受最大上限保护
        host.show("提示 A")
        host.show("提示 B")
        host.show("提示 C")
        assertEquals(2, host.pendingCount)

        // 撤销类高优先级 Toast 立即插队呈现
        var undone = false
        host.showUndo("已减少此类推荐") { undone = true }
        assertEquals("已减少此类推荐", host.message)
        assertNotNull(host.current?.undo)
        host.current?.undo?.invoke()
        assertTrue(undone)

        // 依次推进队列直至清空，并保留最后一次 displayed 快照供退出动画渲染，避免首帧闪失
        host.dismiss()
        assertEquals("提示 B", host.message)
        host.dismiss()
        assertEquals("提示 C", host.message)
        host.dismiss()
        assertNull(host.message)
        assertEquals("提示 C", host.displayed?.text)
    }

    @Test
    fun contextMenuArrangementAndConfirmDialogDestructiveSemantics() {
        assertEquals(ContextMenuArrangement.STACKED_VERTICAL, resolveContextMenuArrangement(widthDp = 411, heightDp = 891))
        assertEquals(ContextMenuArrangement.STACKED_VERTICAL, resolveContextMenuArrangement(widthDp = 1280, heightDp = 800))
        assertEquals(ContextMenuArrangement.SIDE_BY_SIDE_HORIZONTAL, resolveContextMenuArrangement(widthDp = 891, heightDp = 411))
        assertEquals(ContextMenuArrangement.SIDE_BY_SIDE_HORIZONTAL, resolveContextMenuArrangement(widthDp = 780, heightDp = 360))

        assertTrue(isDestructiveConfirmLabel("确认删除"))
        assertTrue(isDestructiveConfirmLabel("清空全部"))
        assertTrue(isDestructiveConfirmLabel("恢复默认"))
        assertTrue(isDestructiveConfirmLabel("移除记录"))
        assertFalse(isDestructiveConfirmLabel("立即播放"))
        assertFalse(isDestructiveConfirmLabel("保存设置"))

        val dialogHost = ConfirmDialogHostState()
        val tokenA = Any()
        val tokenB = Any()
        val req1 = ConfirmDialogRequest("标题", "内容", "删除", onDismiss = {}, onConfirm = {})
        val req1Dup = ConfirmDialogRequest("标题", "内容", "删除", onDismiss = {}, onConfirm = {})
        dialogHost.show(tokenA, req1)
        val storedRef = dialogHost.active
        assertNotNull(storedRef)
        assertTrue(storedRef!!.destructive)
        // 相同 token 与相同文案参数不触发冗余状态对象替换
        dialogHost.show(tokenA, req1Dup)
        assertTrue(dialogHost.active === storedRef)
        // 不同 token 不能误关闭当前弹窗
        dialogHost.dismiss(tokenB)
        assertNotNull(dialogHost.active)
        dialogHost.dismiss(tokenA)
        assertNull(dialogHost.active)
    }

    @Test
    fun collapsedHeaderMetricsPreventNarrowCollisionAndDeduplicateTabletRail() {
        // 窄屏手机（内宽 304dp）：中间标题安全距必须大于左侧片源最大宽与右侧双按钮宽度，绝不撞车
        val narrowPhone = resolveCollapsedHeaderMetrics(barInnerWidthDp = 304, useTabletSideRail = false)
        assertTrue(narrowPhone.showLeadingBrand)
        assertTrue(narrowPhone.showTrailingActions)
        assertTrue(narrowPhone.centerSafeHorizontalPaddingDp > narrowPhone.sourceMaxWidthDp)
        assertTrue(304 - narrowPhone.centerSafeHorizontalPaddingDp * 2 >= 88)

        // 标准手机（内宽 355dp）
        val standardPhone = resolveCollapsedHeaderMetrics(barInnerWidthDp = 355, useTabletSideRail = false)
        assertTrue(standardPhone.centerSafeHorizontalPaddingDp > standardPhone.sourceMaxWidthDp)
        assertTrue(standardPhone.sourceMaxWidthDp >= narrowPhone.sourceMaxWidthDp)

        // 平板侧轨模式：自动隐藏重复的品牌图标与搜索/设置按钮，释放更大片源与标题空间
        val tablet = resolveCollapsedHeaderMetrics(barInnerWidthDp = 636, useTabletSideRail = true)
        assertFalse(tablet.showLeadingBrand)
        assertFalse(tablet.showTrailingActions)
        assertTrue(tablet.sourceMaxWidthDp >= 140)
        assertTrue(tablet.centerSafeHorizontalPaddingDp > tablet.sourceMaxWidthDp)
    }

    @Test
    fun slidingTabsCenteringAndAppliedFilterChipsExtraction() {
        // 首项居左不越界，中间/末项平滑居中并夹紧在 [0, maxScrollPx]
        assertEquals(0, resolveCenteredScrollTarget(itemLeftPx = 0f, itemWidthPx = 80f, paddingStartPx = 12f, viewportWidthPx = 360, maxScrollPx = 400))
        assertEquals(182, resolveCenteredScrollTarget(itemLeftPx = 300f, itemWidthPx = 100f, paddingStartPx = 12f, viewportWidthPx = 360, maxScrollPx = 400))
        assertEquals(400, resolveCenteredScrollTarget(itemLeftPx = 700f, itemWidthPx = 100f, paddingStartPx = 12f, viewportWidthPx = 360, maxScrollPx = 400))
        assertEquals(0, resolveCenteredScrollTarget(itemLeftPx = 200f, itemWidthPx = 80f, paddingStartPx = 12f, viewportWidthPx = 360, maxScrollPx = 0))

        // 仅提取生效的非子分类多维筛选条件，自动过滤默认项与子分类
        val facets = listOf(
            CatalogFacet(CatalogSubtype, "子分类", listOf(CatalogOption("1", "动作"), CatalogOption("2", "喜剧")), defaultValue = "1"),
            CatalogFacet("year", "年份", listOf(CatalogOption("", "全部"), CatalogOption("2025", "2025"), CatalogOption("2024", "2024")), defaultValue = ""),
            CatalogFacet("area", "地区", listOf(CatalogOption("", "全部"), CatalogOption("jp", "日本")), defaultValue = ""),
            CatalogFacet("sort", "排序", listOf(CatalogOption("time", "最新"), CatalogOption("score", "高分")), defaultValue = "time"),
        )
        val active = mapOf(
            CatalogSubtype to "2",
            "year" to "2025",
            "area" to "jp",
            "sort" to "time",
        )
        val chips = resolveAppliedFilterChips(facets, active)
        assertEquals(listOf("2025", "日本"), chips.map { it.label })
        assertEquals(listOf("year", "area"), chips.map { it.facet.key })
    }

    @Test
    fun infiniteCinemaCarouselAndResumeSubtitleHelpersWorkAcrossBoundaries() {
        // 单条不开启虚拟无限页；多条从居中对齐到 itemCount 整倍数的页号起播，确保初始落在索引 0
        assertEquals(0, resolveInfiniteCarouselStartPage(1))
        val start5 = resolveInfiniteCarouselStartPage(5)
        assertTrue(start5 > 1_000)
        assertEquals(0, resolveInfiniteCarouselIndex(start5, 5))
        assertEquals(4, resolveInfiniteCarouselIndex(start5 - 1, 5))
        assertEquals(0, resolveInfiniteCarouselIndex(start5 + 5, 5))
        assertEquals(2, resolveInfiniteCarouselIndex(start5 + 7, 5))

        // 最短路径跳转：5 部片从索引 4 点第 0 点应向前 +1，从索引 0 点第 4 点应向后 -1
        assertEquals(1, resolveShortestCarouselDelta(currentRealIndex = 4, targetRealIndex = 0, itemCount = 5))
        assertEquals(-1, resolveShortestCarouselDelta(currentRealIndex = 0, targetRealIndex = 4, itemCount = 5))
        assertEquals(2, resolveShortestCarouselDelta(currentRealIndex = 1, targetRealIndex = 3, itemCount = 5))
        assertEquals(0, resolveShortestCarouselDelta(currentRealIndex = 2, targetRealIndex = 2, itemCount = 5))

        val series = Movie(
            id = "m-series",
            title = "鬼灭之刃",
            category = "动漫",
            year = "2024",
            region = "日本",
            genres = "动作",
            score = "9.2",
            status = "全12集",
            poster = "https://img/p.jpg",
            backdrop = "",
            synopsis = "",
            episodeCount = 12,
            durationMillis = 1_466_000L,
        )
        // 播放中带剩余时长
        val midRecord = WatchHistory(series.id, episode = 8, positionMillis = 161_000L, durationMillis = 1_466_000L, watchedAt = 1L)
        assertEquals("第8集 · 已看 02:41 · 剩 21:45", resolveResumeSubtitle(series, midRecord))
        // 无总时长回退仅展示已看
        val unknownDuration = WatchHistory(series.id, episode = 3, positionMillis = 300_000L, durationMillis = 0L, watchedAt = 1L)
        assertEquals("第3集 · 已看 05:00", resolveResumeSubtitle(series, unknownDuration))
        // 非末集已看完
        val epDone = WatchHistory(series.id, episode = 8, positionMillis = 1_440_000L, durationMillis = 1_466_000L, watchedAt = 1L)
        assertEquals("第8集 · 本集已看完", resolveResumeSubtitle(series, epDone))
        // 全剧末集已看完
        val allDone = WatchHistory(series.id, episode = 12, positionMillis = 1_440_000L, durationMillis = 1_466_000L, watchedAt = 1L)
        assertEquals("第12集 · 已看完", resolveResumeSubtitle(series, allDone))
    }

    @Test
    fun transientColdStartRetryRecoversOnceWithoutRetryingNonIoOrCancellation() = runBlocking {
        var ioAttempts = 0
        val recovered = runWithTransientRetry(allowRetry = true, retryDelayMillis = 1L) {
            ioAttempts++
            if (ioAttempts == 1) throw SocketTimeoutException("cold handshake reset")
            "ok"
        }
        assertEquals("ok", recovered)
        assertEquals(2, ioAttempts)

        var fatalAttempts = 0
        val fatalCaught = runCatching {
            runWithTransientRetry(allowRetry = true, retryDelayMillis = 1L) {
                fatalAttempts++
                throw IllegalStateException("片源已移除")
            }
        }
        assertTrue(fatalCaught.isFailure)
        assertEquals(1, fatalAttempts)

        var cancelAttempts = 0
        var cancelledCaught = false
        try {
            runWithTransientRetry(allowRetry = true, retryDelayMillis = 1L) {
                cancelAttempts++
                throw CancellationException("switched source")
            }
        } catch (_: CancellationException) {
            cancelledCaught = true
        }
        assertTrue(cancelledCaught)
        assertEquals(1, cancelAttempts)
    }

    @Test
    fun recommendationsPreventVarietyAndHkTwFloodingWhilePreservingClassicFilmsAndUserTaste() {
        val now = 1_797_500_000_000L
        fun item(
            id: String,
            category: String,
            region: String,
            genres: String,
            status: String = "更新至10集",
            episodes: Int = 10,
            score: String = "",
            year: String = "2026",
            updated: Long = now,
        ) = Movie(
            id = id, title = id, category = category, year = year, region = region, genres = genres,
            score = score, status = status, poster = "https://img/$id.jpg", backdrop = "", synopsis = "",
            episodeCount = episodes, durationMillis = 2_700_000L, updatedAtMillis = updated,
        )

        // 模拟真实采集站首屏被日更综艺与台湾/香港八点档霸屏的场景
        val floodedPool = listOf(
            item("v1", "大陆综艺", "大陆", "综艺,真人秀", "更新至20261218期", 48),
            item("v2", "港台综艺", "台湾", "综艺,脱口秀", "更新至20261218期", 120),
            item("v3", "大陆综艺", "大陆", "综艺", "更新至20261218期", 30),
            item("tw1", "台湾剧", "台湾", "剧情", "更新至第312集", 312),
            item("hk1", "香港剧", "香港", "家庭", "更新至第2400集", 2400),
            item("tw2", "港台剧", "台湾", "爱情", "更新至第180集", 180),
            item("s1", "短剧", "大陆", "短剧,逆袭", "全80集", 80),
            item("m1", "科幻片", "美国", "科幻,动作", "HD", 1, score = "8.3"),
            item("m2", "电影", "香港", "警匪,剧情", "HD", 1, score = "9.2", year = "2002"), // 经典港片电影不可误伤
            item("d1", "国产剧", "大陆", "悬疑,犯罪", "更新至16集", 24, score = "8.1"),
            item("a1", "日韩动漫", "日本", "热血,奇幻", "更新至12集", 24, score = "8.7"),
            item("d2", "欧美剧", "美国", "科幻,惊悚", "全8集", 8, score = "8.4"),
            item("doc1", "纪录片", "英国", "纪录片,自然", "全6集", 6, score = "9.0"),
        )
        // 经典港片电影不被判定为港台日更剧
        val classicHkFilm = floodedPool.first { it.id == "m2" }
        assertFalse(classicHkFilm.isHkTwDramaOrVariety())
        assertFalse(classicHkFilm.isDailyChatterCategory())

        // 1. 喜欢看动漫的用户：前 3 位绝不出现未偏好的综艺或港台剧，前 12 位严格限额不扎堆
        val animeWatcher = ViewingProfile(
            watched = listOf(item("w-anime", "日韩动漫", "日本", "热血,奇幻", "全12集", 12)),
            favorites = emptyList(),
            weights = mapOf("w-anime" to 4),
        )
        val picks = personalPicks(floodedPool, animeWatcher, RecommendationFeedbackSnapshot(), now, 2026, seed = 7, start = 0)
        assertEquals(floodedPool.size, picks.size)
        val top3 = picks.take(3).map { it.movie }
        assertTrue("前 3 推荐位不应被综艺/港台日更剧占据: ${top3.map { it.id }}", top3.none { it.isSecondaryFloodCandidate() })
        val top8 = picks.take(8).map { it.movie }
        assertTrue(top8.count { it.isDailyChatterCategory() } <= 2)
        assertTrue(top8.count { it.isHkTwDramaOrVariety() } <= 2)

        // 2. 近期热门同样不应让日更综艺/台湾八点档垄断前三
        val trendingTop3 = curateRecommendations(
            floodedPool, RecommendationMode.TRENDING, emptyList(), emptyList(), RecommendationFeedbackSnapshot(), currentYear = 2026, now = now,
        ).take(3)
        assertTrue("近期热门前 3 不应被无热度日更综艺/港台肥皂剧垄断: ${trendingTop3.map { it.id }}", trendingTop3.none { it.isSecondaryFloodCandidate() })

        // 3. 真正爱看综艺的用户不应被强行压制综艺
        val varietyFan = ViewingProfile(
            watched = listOf(item("w-var", "大陆综艺", "大陆", "综艺,真人秀", "更新至10期", 10)),
            favorites = emptyList(),
            weights = mapOf("w-var" to 5),
        )
        val fanTop3 = personalPicks(floodedPool, varietyFan, RecommendationFeedbackSnapshot(), now, 2026, seed = 7, start = 0).take(3).map { it.movie }
        assertTrue("综艺偏好用户前 3 应包含综艺: ${fanTop3.map { it.id }}", fanTop3.any { it.isDailyChatterCategory() })

        // 4. 首页补充频道优先主力影视（跳过综艺/短剧），且子分类跳过香港剧/台湾剧
        val channels = listOf("推荐", "电影", "剧集", "动漫", "综艺", "短剧").map { CatalogChannel(it, it) }
        val sup = supplementalChannels(channels, batch = 0, top = listOf(item("top-v", "大陆综艺", "大陆", "综艺")))
        assertTrue(sup.none { it.label == "综艺" || it.label == "短剧" })

        val dramaFacet = CatalogFacet(
            CatalogSubtype,
            "子分类",
            listOf(CatalogOption("hk", "香港剧"), CatalogOption("tw", "台湾剧"), CatalogOption("cn", "国产剧"), CatalogOption("us", "欧美剧")),
            defaultValue = "hk",
        )
        val dir = SourceCatalog(listOf(CatalogChannel("drama", "剧集")), mapOf("drama" to listOf(dramaFacet)))
        val dramaQuery = categoryQueries("src", dir, batch = 1, top = emptyList()).single()
        assertEquals("cn", dramaQuery.filters[CatalogSubtype])
    }

    @Test
    fun posterStatusDenoisingAndBatchLocalStaggerBounds() {
        // 常见无差异分辨率/字幕组合噪声必须全部清除
        listOf("HD中字", "HD国语中字", "BD1080P中英双字", "TC抢先版", "高清中字", "1080P", "中字", "国语版").forEach { raw ->
            assertEquals("噪声标签未过滤: $raw", "", PosterBadgePolicy.displayPosterStatus(raw))
        }
        // 高价值剧集进度与顶级规格必须保留
        listOf("更新至第09集", "全24集", "已完结", "4K HDR", "IMAX 2160P", "导演剪辑版").forEach { raw ->
            assertEquals(raw, PosterBadgePolicy.displayPosterStatus(raw))
        }
        // 批内局部交错延迟受列数约束且上限不超过 126ms
        assertEquals(0L, computePosterStaggerMillis(localIndex = 0, columns = 3))
        assertEquals(90L, computePosterStaggerMillis(localIndex = 5, columns = 3))
        assertEquals(0L, computePosterStaggerMillis(localIndex = 6, columns = 3))
        assertEquals(126L, computePosterStaggerMillis(localIndex = 7, columns = 6))
        assertEquals(0L, computePosterStaggerMillis(localIndex = 8, columns = 6))
    }

    @Test
    fun searchPanelLocalLibraryAndCurrentSourceHitsRankAndDeduplicateCleanly() {
        fun m(id: String, title: String) = Movie(
            id = id, title = title, category = "动漫", year = "2024", region = "日本", genres = "热血",
            score = "8.9", status = "全12集", poster = "https://img/$id.jpg", backdrop = "", synopsis = "",
            episodeCount = 12, durationMillis = 1_440_000L,
        )
        val a = m("m1", "鬼灭之刃 柱训练篇")
        val b = m("m2", "新鬼灭外传")
        val c = m("m3", "东京食尸鬼")
        val d = m("m4", "鬼灭之刃 无限列车篇")

        // 本地片库直达：历史优先、收藏去重、忽略大小写
        val history = listOf(WatchHistory("m1", episode = 5, positionMillis = 60_000L, durationMillis = 1_440_000L, watchedAt = 2L))
        val lookup = mapOf("m1" to a, "m2" to b, "m3" to c, "m4" to d)
        val localHits = resolveLocalLibrarySearchHits(
            query = "鬼灭",
            history = history,
            favorites = listOf(a, d, c),
            movieById = lookup::get,
        )
        assertEquals(listOf("m1", "m4"), localHits.map { it.movie.id })
        assertTrue(localHits.first().subtitle.startsWith("观看历史"))
        assertEquals("我的收藏", localHits.last().subtitle)

        // 当前片源富媒体联想：前缀匹配排在中间包含前，且保留完整 Movie 对象供海报渲染
        val currentHits = resolveCurrentSourceSearchHits(listOf(c, b, a, d, a), "鬼灭")
        assertEquals(listOf("m1", "m4", "m2", "m3"), currentHits.map { it.id })
        assertTrue(resolveCurrentSourceSearchHits(listOf(a), "   ").isEmpty())
    }

    @Test
    fun filmDetailsCreditParsingAndCollapseFractionClampCleanly() {
        assertEquals(
            listOf("花江夏树", "鬼头明里", "下野纮", "松冈祯丞"),
            parseCreditNames("花江夏树, 鬼头明里、未知 / 下野纮，花江夏树 | 内详; 松冈祯丞"),
        )
        assertTrue(parseCreditNames("未知 / 不详 / 暂无").isEmpty())
        assertEquals(2, parseCreditNames("A,B,C,D", limit = 2).size)

        assertEquals(0f, computeDetailCollapseFraction(scrollPx = -10f, collapseRangePx = 220f), 0.001f)
        assertEquals(0.5f, computeDetailCollapseFraction(scrollPx = 110f, collapseRangePx = 220f), 0.001f)
        assertEquals(1f, computeDetailCollapseFraction(scrollPx = 500f, collapseRangePx = 220f), 0.001f)
        assertEquals(0f, computeDetailCollapseFraction(scrollPx = 100f, collapseRangePx = 0f), 0.001f)
    }

    @Test
    fun personCreditSearchMatchesNormalizedDirectorAndCastAndRanksCleanly() {
        // 清洗角色括号注释、统一中英文间隔号并去重
        assertEquals(
            listOf("克里斯托弗·诺兰", "成龙", "周星驰"),
            parseCreditNames("克里斯托弗・诺兰, 克里斯托弗·诺兰, 成龙(饰陈家驹) / 周星驰 饰演 尹天仇"),
        )

        val interstellar = Movie(
            id = "m-interstellar",
            title = "星际穿越",
            category = "电影",
            year = "2014",
            region = "美国",
            genres = "科幻",
            score = "9.4",
            status = "HD",
            poster = "",
            backdrop = "",
            synopsis = "",
            episodeCount = 1,
            durationMillis = 10_000_000L,
            director = "克里斯托弗・诺兰",
            cast = "马修·麦康纳, 安妮·海瑟薇",
        )
        val kungFu = Movie(
            id = "m-kungfu",
            title = "功夫",
            category = "电影",
            year = "2004",
            region = "香港",
            genres = "喜剧",
            score = "8.8",
            status = "HD",
            poster = "",
            backdrop = "",
            synopsis = "",
            episodeCount = 1,
            durationMillis = 6_000_000L,
            director = "周星驰",
            cast = "周星驰, 元秋, 元华",
        )
        val documentary = Movie(
            id = "m-doc",
            title = "周星驰喜剧特辑",
            category = "纪录片",
            year = "2020",
            region = "香港",
            genres = "纪录",
            score = "8.0",
            status = "HD",
            poster = "",
            backdrop = "",
            synopsis = "",
            episodeCount = 1,
            durationMillis = 3_600_000L,
        )

        // 支持不同间隔号（· / ・ / 无间隔号）匹配导演与主演
        assertTrue(interstellar.matchesSearchKeyword("克里斯托弗·诺兰"))
        assertTrue(interstellar.matchesSearchKeyword("克里斯托弗诺兰"))
        assertTrue(interstellar.matchesSearchKeyword("安妮·海瑟薇"))
        assertFalse(interstellar.matchesSearchKeyword("张艺谋"))

        // 命中排序：片名前缀(0) < 演职员精确(2) < 演职员包含(3)
        assertEquals(0, documentary.searchMatchRank("周星驰"))
        assertEquals(2, kungFu.searchMatchRank("周星驰"))
        assertEquals(3, interstellar.searchMatchRank("诺兰"))

        // 演职员命中提示标签（片名命中时不重复展示）
        assertEquals("导演：克里斯托弗·诺兰", interstellar.matchedCreditSummary("克里斯托弗·诺兰"))
        assertEquals("主演：安妮·海瑟薇", interstellar.matchedCreditSummary("安妮·海瑟薇"))
        assertNull(documentary.matchedCreditSummary("周星驰"))

        // 外文姓名兜底词生成
        assertEquals(listOf("诺兰"), personFallbackSearchQueries("克里斯托弗·诺兰"))
        assertEquals(listOf("宫崎骏", "宫崎骏".take(0)).filter { it.isNotEmpty() }, personFallbackSearchQueries("宫崎 骏"))

        // 本地目录与本地片库直达均可搜索导演/主演并带提示
        val page = localCatalogPage(listOf(interstellar, kungFu), page = 0, channelId = CatalogRecommend, query = "克里斯托弗·诺兰", filters = emptyMap())
        assertEquals(listOf("m-interstellar"), page.items.map { it.id })

        val localHits = resolveLocalLibrarySearchHits(
            query = "安妮·海瑟薇",
            history = emptyList(),
            favorites = listOf(interstellar, kungFu),
            movieById = { null },
        )
        assertEquals(listOf("m-interstellar"), localHits.map { it.movie.id })
        assertTrue(localHits.single().subtitle.contains("主演：安妮·海瑟薇"))
    }

    @Test
    fun playerFineScrubbingMarkersLayoutModesAndEpisodeAutoScrollWorkAccurately() {
        // 纵向拉升精细倍速挡位
        assertEquals(ScrubPrecision.NORMAL, resolveScrubPrecision(10f))
        assertEquals(ScrubPrecision.FINE, resolveScrubPrecision(40f))
        assertEquals(ScrubPrecision.ULTRA_FINE, resolveScrubPrecision(100f))

        // 精细倍速增量推进无跳变且支持 LTR / RTL 边界夹紧
        assertEquals(0.525f, advanceScrubFraction(0.50f, stepDxPx = 100f, usableWidthPx = 1000f, isLtr = true, precision = ScrubPrecision.FINE), 0.0001f)
        assertEquals(0.490f, advanceScrubFraction(0.50f, stepDxPx = 100f, usableWidthPx = 1000f, isLtr = false, precision = ScrubPrecision.ULTRA_FINE), 0.0001f)
        assertEquals(1.0f, advanceScrubFraction(0.99f, stepDxPx = 500f, usableWidthPx = 1000f, isLtr = true, precision = ScrubPrecision.NORMAL), 0.0001f)

        // 进度条语义化标记近邻识别
        val markers = SeekTrackMarkers(introEndFraction = 0.08f, outroStartFraction = 0.92f, bookmarkFractions = listOf(0.45f))
        assertEquals("片头结束", markers.labelNear(0.085f))
        assertEquals("片尾起点", markers.labelNear(0.918f))
        assertEquals("精彩书签", markers.labelNear(0.452f))
        assertNull(markers.labelNear(0.30f))

        // 播放控制栏自适应布局模式（竖屏全屏必须走双排，防止时间码被压为 0dp）
        assertEquals(PlayerControlsLayoutMode.FULLSCREEN_COMPACT_TWO_ROW, resolvePlayerControlsLayoutMode(fullscreen = true, controlsWidthDp = 390f, fontScale = 1.0f))
        assertEquals(PlayerControlsLayoutMode.FULLSCREEN_SINGLE_ROW, resolvePlayerControlsLayoutMode(fullscreen = true, controlsWidthDp = 760f, fontScale = 1.0f))
        assertEquals(PlayerControlsLayoutMode.FULLSCREEN_COMPACT_TWO_ROW, resolvePlayerControlsLayoutMode(fullscreen = true, controlsWidthDp = 760f, fontScale = 1.35f))
        assertEquals(PlayerControlsLayoutMode.PORTRAIT_WIDE_SINGLE_ROW, resolvePlayerControlsLayoutMode(fullscreen = false, controlsWidthDp = 640f, fontScale = 1.0f))
        assertEquals(PlayerControlsLayoutMode.PORTRAIT_TWO_ROW, resolvePlayerControlsLayoutMode(fullscreen = false, controlsWidthDp = 390f, fontScale = 1.0f))

        // 横向选集速览自动定位当前集（正序/倒序/边界）
        val eps = (1..60).map { Episode(it, "第${it}集", "https://example.com/$it.m3u8") }
        assertEquals(0, resolveEpisodeAutoScrollIndex(eps, currentEpisodeNumber = 1))
        assertEquals(26, resolveEpisodeAutoScrollIndex(eps, currentEpisodeNumber = 28))
        assertEquals(58, resolveEpisodeAutoScrollIndex(eps, currentEpisodeNumber = 60))
        assertEquals(31, resolveEpisodeAutoScrollIndex(eps.asReversed(), currentEpisodeNumber = 28))
        assertEquals(0, resolveEpisodeAutoScrollIndex(emptyList(), currentEpisodeNumber = 1))

        // 静音状态切换
        val mock = MockPlayerController()
        assertFalse(mock.isMuted)
        mock.setMuted(true)
        assertTrue(mock.isMuted)
        mock.setMuted(false)
        assertFalse(mock.isMuted)
    }

    @Test
    fun playerGesturesHoldSpeedDragAndNightDimFilterWorkSmoothly() {
        // 长按倍速按住后左右滑动在 2x / 3x / 4x 间切档
        assertEquals(2f, resolveHoldSpeedFromDrag(baseSpeed = 2f, dragDxDp = 0f), 0.001f)
        assertEquals(3f, resolveHoldSpeedFromDrag(baseSpeed = 2f, dragDxDp = 64f), 0.001f)
        assertEquals(4f, resolveHoldSpeedFromDrag(baseSpeed = 2f, dragDxDp = 130f), 0.001f)
        assertEquals(4f, resolveHoldSpeedFromDrag(baseSpeed = 2f, dragDxDp = 400f), 0.001f)
        assertEquals(2f, resolveHoldSpeedFromDrag(baseSpeed = 3f, dragDxDp = -64f), 0.001f)
        assertEquals(2f, resolveHoldSpeedFromDrag(baseSpeed = 3f, dragDxDp = -220f), 0.001f)

        // 亮度下拉低于 2% 后无缝启用软件级暗夜护眼柔光遮罩
        val (brightNormal, dimNormal) = resolveBrightnessAndNightDim(0.55f)
        assertEquals(0.55f, brightNormal, 0.001f)
        assertEquals(0f, dimNormal, 0.001f)

        val (brightFloor, dimFloor) = resolveBrightnessAndNightDim(0.02f)
        assertEquals(0.02f, brightFloor, 0.001f)
        assertEquals(0f, dimFloor, 0.001f)

        val (brightNight, dimNight) = resolveBrightnessAndNightDim(-0.28f)
        assertEquals(0.02f, brightNight, 0.001f)
        assertEquals(0.30f, dimNight, 0.001f)

        val (_, dimMax) = resolveBrightnessAndNightDim(-1.5f)
        assertEquals(0.62f, dimMax, 0.001f)
    }

    @Test
    fun bottomRightOverlayPriorityQueuePreventsConcurrentCollisions() {
        assertEquals(
            BottomRightOverlaySlot.ERROR,
            resolveBottomRightOverlay(hasError = true, showAutoNext = true, showSpeed = true, showIntroSkip = true),
        )
        assertEquals(
            BottomRightOverlaySlot.AUTO_NEXT,
            resolveBottomRightOverlay(hasError = false, showAutoNext = true, showSpeed = true, showIntroSkip = true),
        )
        assertEquals(
            BottomRightOverlaySlot.SPEED_PICKER,
            resolveBottomRightOverlay(hasError = false, showAutoNext = false, showSpeed = true, showIntroSkip = true),
        )
        assertEquals(
            BottomRightOverlaySlot.INTRO_SKIP,
            resolveBottomRightOverlay(hasError = false, showAutoNext = false, showSpeed = false, showIntroSkip = true),
        )
        assertEquals(
            BottomRightOverlaySlot.NONE,
            resolveBottomRightOverlay(hasError = false, showAutoNext = false, showSpeed = false, showIntroSkip = false),
        )
    }

    @Test
    fun floatingWindowEdgeDockSpeedCycleAndMediaSessionMappingWorkCleanly() {
        // 贴边听剧判定：超过 42% 窗宽拖出左/右边界即贴边收起，否则常规吸附
        assertEquals(-1, shouldDockFloatingToEdge(windowX = -100, windowWidth = 220, screenLeft = 0, screenRight = 1080))
        assertEquals(1, shouldDockFloatingToEdge(windowX = 960, windowWidth = 220, screenLeft = 0, screenRight = 1080))
        assertEquals(0, shouldDockFloatingToEdge(windowX = -40, windowWidth = 220, screenLeft = 0, screenRight = 1080))
        assertEquals(0, shouldDockFloatingToEdge(windowX = 860, windowWidth = 220, screenLeft = 0, screenRight = 1080))

        // 小窗倍速循环与标签格式化
        assertEquals(1.25f, nextFloatingSpeed(1.0f), 0.001f)
        assertEquals(1.5f, nextFloatingSpeed(1.25f), 0.001f)
        assertEquals(2.0f, nextFloatingSpeed(1.5f), 0.001f)
        assertEquals(1.0f, nextFloatingSpeed(2.0f), 0.001f)
        assertEquals("1×", formatFloatingSpeedLabel(1.0f))
        assertEquals("1.25×", formatFloatingSpeedLabel(1.25f))
        assertEquals("1.5×", formatFloatingSpeedLabel(1.5f))
        assertEquals("2×", formatFloatingSpeedLabel(2.0f))

        // MediaSession 状态码与能力位掩码映射
        assertEquals(android.media.session.PlaybackState.STATE_ERROR, resolveMediaSessionPlaybackStateCode(isPlaying = true, isBuffering = false, hasError = true))
        assertEquals(android.media.session.PlaybackState.STATE_BUFFERING, resolveMediaSessionPlaybackStateCode(isPlaying = false, isBuffering = true, hasError = false))
        assertEquals(android.media.session.PlaybackState.STATE_PLAYING, resolveMediaSessionPlaybackStateCode(isPlaying = true, isBuffering = false, hasError = false))
        assertEquals(android.media.session.PlaybackState.STATE_PAUSED, resolveMediaSessionPlaybackStateCode(isPlaying = false, isBuffering = false, hasError = false))

        val actionsWithNext = resolveMediaSessionActions(canSkipNext = true)
        val actionsSingle = resolveMediaSessionActions(canSkipNext = false)
        assertTrue((actionsWithNext and android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT) != 0L)
        assertEquals(0L, actionsSingle and android.media.session.PlaybackState.ACTION_SKIP_TO_NEXT)
        assertTrue((actionsSingle and android.media.session.PlaybackState.ACTION_SEEK_TO) != 0L)
    }

    @Test
    fun historySwipeSlopeLockAndOfflineTabBadgeFormatAccurately() {
        // 左滑删除斜率锁：必须明确向左拖动且 |dx| >= 1.4*|dy|
        assertTrue(isLeftSwipeDeleteIntent(dx = -48f, dy = 8f, touchSlop = 16f))
        assertTrue(isLeftSwipeDeleteIntent(dx = -48f, dy = -20f, touchSlop = 16f))
        // 向右滑动（应交还 HorizontalPager）绝不触发
        assertFalse(isLeftSwipeDeleteIntent(dx = 48f, dy = 4f, touchSlop = 16f))
        // 纵向滚动（应交还 LazyVerticalGrid）绝不触发
        assertFalse(isLeftSwipeDeleteIntent(dx = -24f, dy = 32f, touchSlop = 16f))
        // 低于 touchSlop 微抖不触发
        assertFalse(isLeftSwipeDeleteIntent(dx = -10f, dy = 0f, touchSlop = 16f))

        // 离线缓存 Tab 活跃下载动态徽标
        assertEquals("缓存", formatOfflineTabLabel(totalCount = 0, activeDownloads = 0))
        assertEquals("缓存 8", formatOfflineTabLabel(totalCount = 8, activeDownloads = 0))
        assertEquals("缓存 12 · ↓2", formatOfflineTabLabel(totalCount = 12, activeDownloads = 2))
        assertEquals("缓存 ↓1", formatOfflineTabLabel(totalCount = 0, activeDownloads = 1))
    }

    @Test
    fun watchStatsMultiRangeScopingDurationSplitAndNewUserThresholdWorkAccurately() {
        // 新用户累计不足 10 分钟隐藏片库汇总卡
        assertFalse(shouldShowWatchStatsSummary(0L))
        assertFalse(shouldShowWatchStatsSummary(599L))
        assertTrue(shouldShowWatchStatsSummary(600L))

        // 大数字与单位分级拆分，确保窄屏指标卡不截断
        assertEquals("12.6" to "小时", WatchStatsEngine.splitDurationParts(45_360L))
        assertEquals("1" to "小时", WatchStatsEngine.splitDurationParts(3_600L))
        assertEquals("30" to "分钟", WatchStatsEngine.splitDurationParts(1_800L))
        assertEquals("42" to "秒", WatchStatsEngine.splitDurationParts(42L))
        assertEquals("0" to "分钟", WatchStatsEngine.splitDurationParts(0L))

        // 近 7 天 / 近 30 天 / 近 90 天口径隔离，文案与真实口径一致
        val now = 1_760_000_000_000L
        val dayMs = 86_400_000L
        val scifi = Movie(
            id = "m-scifi", title = "星际漫游", category = "电影", year = "2025",
            region = "美国", genres = "科幻", score = "9.0", status = "",
            poster = "", backdrop = "", synopsis = "", episodeCount = 1, durationMillis = 7_200_000L,
        )
        val mystery = Movie(
            id = "m-mys", title = "迷雾追凶", category = "剧集", year = "2024",
            region = "中国", genres = "悬疑", score = "8.7", status = "",
            poster = "", backdrop = "", synopsis = "", episodeCount = 12, durationMillis = 2_700_000L,
        )
        var buckets = emptyMap<String, DailyWatchBucket>()
        buckets = WatchStatsEngine.recordDelta(buckets, scifi, 300L, now)
        buckets = WatchStatsEngine.recordDelta(buckets, mystery, 300L, now - 15L * dayMs)
        buckets = WatchStatsEngine.recordDelta(buckets, mystery, 300L, now - 50L * dayMs)

        val report = WatchStatsEngine.buildReport(buckets, now) { id ->
            if (id == "m-scifi") "星际漫游" else "迷雾追凶"
        }
        val scope7 = report.scopeFor(WatchReportRange.DAYS_7)
        val scope30 = report.scopeFor(WatchReportRange.DAYS_30)
        val scopeAll = report.scopeFor(WatchReportRange.ALL)

        assertEquals(300L, scope7.seconds)
        assertEquals("科幻", scope7.favoriteGenres.first().genre)
        assertTrue(scope7.personaSubtitle.contains("近 7 天"))

        assertEquals(600L, scope30.seconds)
        assertEquals(2, scope30.activeDays)
        assertTrue(scope30.personaSubtitle.contains("近 30 天"))

        assertEquals(900L, scopeAll.seconds)
        assertEquals("悬疑", scopeAll.favoriteGenres.first().genre)
        assertTrue(scopeAll.personaSubtitle.contains("近 90 天"))
    }

    @Test
    fun offlineGroupDefaultExpansionWidgetResponsiveLayoutAndSettingsFourTabsWorkCleanly() {
        val sampleMovie = Movie(
            id = "m-off", title = "测试番剧", category = "动漫", year = "2026",
            region = "日本", genres = "动漫", score = "8.5", status = "",
            poster = "", backdrop = "", synopsis = "", episodeCount = 12, durationMillis = 1_440_000L,
        )
        fun rec(ep: Int, status: OfflineStatus) = OfflineRecord(
            cacheKey = "k-$ep", movie = sampleMovie, routeId = "r1", routeName = "线路1",
            routeEpisodeCount = 12, episode = ep, episodeName = "第${ep}集",
            url = "https://example.com/$ep.m3u8", status = status, bytes = 1024L,
        )
        assertTrue(defaultOfflineGroupExpanded((1..3).map { rec(it, OfflineStatus.COMPLETED) }))
        assertFalse(defaultOfflineGroupExpanded((1..5).map { rec(it, OfflineStatus.COMPLETED) }))
        assertTrue(defaultOfflineGroupExpanded((1..4).map { rec(it, OfflineStatus.COMPLETED) } + rec(5, OfflineStatus.DOWNLOADING)))

        // 桌面小组件 4x1 vs 4x2 响应式判定与完播续播文案
        assertFalse(resolveWidgetUsesExpandedLayout(minHeightDp = 80, recentCount = 3))
        assertFalse(resolveWidgetUsesExpandedLayout(minHeightDp = 130, recentCount = 1))
        assertTrue(resolveWidgetUsesExpandedLayout(minHeightDp = 124, recentCount = 2))

        val midFinished = resolveHistoryDisplayState(WatchHistory("m1", 1, 2_380_000L, 2_400_000L, 1L), totalEpisodes = 24)
        val (midFull, midTag) = formatWidgetResumeSubtitle(1, 24, 2_380_000L, 2_400_000L, midFinished)
        assertEquals("第 1 集已看完 · 续播第 2 集", midFull)
        assertEquals("续播第2集", midTag)

        val allFinished = resolveHistoryDisplayState(WatchHistory("m1", 24, 2_380_000L, 2_400_000L, 1L), totalEpisodes = 24)
        val (allFull, allTag) = formatWidgetResumeSubtitle(24, 24, 2_380_000L, 2_400_000L, allFinished)
        assertEquals("第 24 集 · 已看完", allFull)
        assertEquals("已看完", allTag)

        // 设置中心 4 大分组验证
        assertEquals(listOf("外观", "播放", "片源", "存储"), SettingsTab.entries.map { it.label })
    }

    @Test
    fun glassPresetMatchingAndSourceManagerFilterSortWorkAccurately() {
        // 玻璃预设命中与自定义偏离识别
        assertTrue(glassMatchesPreset(GlassTuning.Default, GlassTuning.Default))
        assertFalse(glassMatchesPreset(GlassTuning.Default.copy(blur = 0.85f), GlassTuning.Default))

        // 片源筛选（仅看可用）、按延迟升序排序与失效源判定
        val sources = listOf(
            TvBoxSource("s-slow", "慢速影视", "https://slow.example/api"),
            TvBoxSource("s-fail", "失效站源", "https://fail.example/api"),
            TvBoxSource("s-fast", "极速影院", "https://fast.example/api"),
            TvBoxSource("s-untested", "未测站源", "https://new.example/api"),
            TvBoxSource("local", "本地 / 直链", ""),
        )
        val checks = mapOf(
            "s-slow" to SourceCheckResult("s-slow", SourceAvailability.AVAILABLE, 820L, "OK", 1L),
            "s-fail" to SourceCheckResult("s-fail", SourceAvailability.FAILED, 0L, "Timeout", 1L),
            "s-fast" to SourceCheckResult("s-fast", SourceAvailability.AVAILABLE, 110L, "OK", 1L),
        )
        assertTrue(isFailedSourceCheck(checks["s-fail"]))
        assertFalse(isFailedSourceCheck(checks["s-fast"]))
        assertFalse(isFailedSourceCheck(null))

        val onlyAvail = filterAndSortManagedSources(sources, checks, query = "", onlyAvailable = true, sortByLatency = false)
        assertEquals(listOf("s-slow", "s-fast", "local"), onlyAvail.map { it.id })

        val sortedByLatency = filterAndSortManagedSources(sources, checks, query = "", onlyAvailable = false, sortByLatency = true)
        assertEquals(listOf("s-fast", "s-slow", "s-untested", "local", "s-fail"), sortedByLatency.map { it.id })

        val queried = filterAndSortManagedSources(sources, checks, query = "极速", onlyAvailable = false, sortByLatency = true)
        assertEquals(listOf("s-fast"), queried.map { it.id })
    }
}
