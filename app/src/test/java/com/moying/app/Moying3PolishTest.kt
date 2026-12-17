package com.moying.app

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
    fun opticalLensGeometryPreventsFoldOverAndPreservesCentralReadingBand() {
        val density = 3f
        val barHeightPx = 64f * density
        val bottomTabs = resolveOpticalLensGeometry(
            style = CatalogGlassStyle.BOTTOM_TABS,
            minDimensionPx = barHeightPx,
            density = density,
            tuning = GlassTuning(refraction = 1f),
            panelExpansion = 1f,
            sliderScale = 1f,
            pressure = 0f,
            selectionLens = true,
        )
        assertTrue("Bottom tabs lens rim should stay <= 24% of bar height", bottomTabs.lensHeightPx <= barHeightPx * 0.24f + 0.5f)
        assertTrue("Refraction must not fold over lens rim", bottomTabs.refractionAmountPx <= bottomTabs.lensHeightPx * 0.90f + 0.5f)

        assertEquals(0f, resolveOpticalDispersion(CatalogGlassStyle.BOTTOM_TABS, pressure = 0f), 0.0001f)
        assertEquals(0f, resolveOpticalDispersion(CatalogGlassStyle.SCROLL, pressure = 0f), 0.0001f)
        assertTrue(resolveOpticalDispersion(CatalogGlassStyle.BOTTOM_TABS, pressure = 0.8f) > 0.3f)
        assertTrue(resolveOpticalDispersion(CatalogGlassStyle.SLIDER_THUMB, pressure = 0f) > 0f)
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
}
