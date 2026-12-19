package com.moying.app

import org.junit.Assert.*
import org.junit.Test

class PlaybackExperienceTest {
    @Test fun savedStepsHaveSafeDefault() {
        for (choice in listOf(5, 10, 15, 30)) assertEquals(choice, PlayerSeekPolicy.normalize(choice))
        assertEquals(10, PlayerSeekPolicy.normalize(-99))
    }
    @Test fun tapAtEitherBoundaryReportsOnlyDistanceTravelled() {
        assertEquals(500L, PlayerSeekPolicy.move(9_500, 10_000, 5_000))
        assertEquals(-300L, PlayerSeekPolicy.move(300, 10_000, -15_000))
        assertEquals(0L, PlayerSeekPolicy.move(0, 0, 10_000))
        assertEquals(0L, PlayerSeekPolicy.move(4_000, -1, -10_000))
    }
    @Test fun seekBadgeKeepsFractionsAtTheEndOfTheFile() {
        assertEquals("<0.1s", PlayerSeekPolicy.durationLabel(20))
        assertEquals("0.7s", PlayerSeekPolicy.durationLabel(750))
        assertEquals("30s", PlayerSeekPolicy.durationLabel(30_000))
    }
    @Test fun systemBackInsetsOnlyReserveEdgesThatExist() {
        assertTrue(isSystemSideEdge(10f, 720, 20f, 0f))
        assertTrue(isSystemSideEdge(710f, 720, 0f, 20f))
        assertFalse(isSystemSideEdge(1f, 720, 0f, 0f))
        assertFalse(isSystemSideEdge(360f, 720, 32f, 32f))
    }
    @Test fun adjacentSubtitlesDoNotShareTheirBoundary() {
        val track = SubtitleTrack("test", listOf(SubtitleCue(100, 200, "a"), SubtitleCue(200, 500, "b")))
        assertEquals(SubtitleSample(null, 150L), track.sampleAt(0, -50))
        assertEquals(SubtitleSample("a", 1L), track.sampleAt(99, 100))
        assertEquals("b", track.activeTextAt(200))
        assertNull(track.activeTextAt(500))
    }
    @Test fun longRunningCueOutlivesMoreThanEightShortCues() {
        val cues = listOf(SubtitleCue(0, 30_000, "旁白")) + List(24) {
            SubtitleCue(1_000L * it, 1_000L * it + 500, "台词$it")
        }
        val track = SubtitleTrack("test", cues)
        assertEquals(SubtitleSample("旁白\n台词20", 400L), track.sampleAt(20_100))
        assertEquals(SubtitleSample("旁白", 450L), track.sampleAt(20_550))
        assertEquals(SubtitleSample(null, null), track.sampleAt(31_000))
    }
    @Test fun identicalTranslationsCollapseAndSecondaryRespectsEmbeddedToggle() {
        val style = SubtitleStyleConfig()
        assertEquals("Hi" to null, combineSubtitleTexts(true, true, "Hi", " Hi ", null, style))
        assertEquals("A" to "B", combineSubtitleTexts(false, true, null, "B", "A", style))
        assertEquals("B" to null, combineSubtitleTexts(false, true, null, "B", "A", style.copy(dualWithEmbedded = false)))
    }
    @Test fun captionWakeupScalesWithSpeedAndDoesNotSpin() {
        assertEquals(100L, subtitleWakeDelay(200, 2f))
        assertEquals(16L, subtitleWakeDelay(2, 4f))
        assertEquals(150L, subtitleWakeDelay(150, Float.NaN))
        assertEquals(500L, subtitleWakeDelay(5000, 1f))
    }
    @Test fun dualCaptionsShareTightSpace() {
        assertEquals(SubtitleSpace(1, 1), subtitleSpace(45f, 18f, 15f, true))
        assertEquals(SubtitleSpace(3, 3), subtitleSpace(220f, 18f, 15f, true))
        assertEquals(SubtitleSpace(5, 0), subtitleSpace(220f, 18f, 15f, false))
    }
    @Test fun offsetWordsDescribeWhenTextAppears() {
        assertEquals("提前 0.5 秒", syncLabel(500))
        assertEquals("延后 0.1 秒", syncLabel(-100))
    }
    @Test fun videoGlassNeedsMovingFramesAndAnActualConsumer() {
        assertTrue(liveVideoGlass(true, false, true, false, true))
        assertTrue(liveVideoGlass(true, false, false, true, true))
        assertFalse(liveVideoGlass(true, false, false, false, true))
        assertFalse(liveVideoGlass(true, true, true, false, true))
        assertFalse(liveVideoGlass(false, false, true, false, true))
        assertFalse(liveVideoGlass(true, false, true, false, false))
    }
    @Test fun onlyLargeFrostedVideoSurfacesGetASmallerFilterLayer() {
        fun scale(width: Float, height: Float, density: Float = 2.5f, blur: Float = .24f) =
            videoGlassRenderScale(width, height, density, blur)
        assertEquals(1f, scale(160f, 160f))
        assertEquals(1f, scale(3000f, 68f))
        assertEquals(1f, scale(1900f, 180f, blur = 0f))
        assertEquals(1f, scale(1900f, 180f, density = 1f))
        assertEquals(.625f, scale(1900f, 180f, density = 2f))
        assertEquals(.5f, scale(1900f, 180f))
    }
    @Test fun adaptiveSamplingDegradesOnlyOnRepeatedPressure() {
        val c = VideoGlassCadence()
        repeat(2) { c.observe(100) }
        assertEquals(33L, c.intervalMillis)
        c.observe(5)
        repeat(3) { c.observe(32) }
        assertEquals(50L, c.intervalMillis)
        repeat(3) { c.observe(80) }
        assertEquals(66L, c.intervalMillis)
        repeat(19) { c.observe(9) }
        assertEquals(66L, c.intervalMillis)
        c.observe(8)
        assertEquals(50L, c.intervalMillis)
        c.reset()
        assertEquals(33L, c.intervalMillis)
    }
    private fun item(mode: DanmakuMode, at: Long = 0L) = DanmakuItem(at, mode, -1, mode.name)
    @Test fun quietCommentWindowsSleepUntilJustBeforeNextItem() {
        val comments = listOf(item(DanmakuMode.BOTTOM, 10_000))
        assertEquals(484L, danmakuIdleMillis(comments, 9_000, 8500, 2f))
        assertEquals(0L, danmakuIdleMillis(comments, 10_200, 8500, 2f))
        assertEquals(Long.MAX_VALUE, danmakuIdleMillis(comments, 21_000, 8500, 2f))
    }
    @Test fun pausedButtonHidesOnlyIntersectingTextWithoutFreeingTheLane() {
        val layout = DanmakuLayout(List(3) { item(DanmakuMode.TOP) }, 8500, true, emptyList(), 12) { 80f }
        fun rows(mask: DanmakuMask?) = buildList<Int> {
            layout.forEachVisible(100, 800f, 3, mask = mask) { _, lane, _ -> add(lane) }
        }
        assertEquals(listOf(0, 1, 2), rows(null))
        assertEquals(listOf(0, 2), rows(DanmakuMask(1, 2, 340f, 460f)))
        assertEquals(listOf(0, 1, 2), rows(DanmakuMask(1, 2, 440f, 500f)))
        assertEquals(listOf(0, 1, 2), rows(null))
    }
    @Test fun differentModesNeverClaimTheSamePhysicalRow() {
        val items = listOf(item(DanmakuMode.TOP), item(DanmakuMode.SCROLL), item(DanmakuMode.BOTTOM))
        val layout = DanmakuLayout(items, 8500, true, emptyList(), 12) { 80f }
        val rows = mutableListOf<Int>()
        layout.forEachVisible(100, 800f, 3) { it, lane, _ ->
            rows += if (it.mode == DanmakuMode.BOTTOM) 2 - lane else lane
        }
        assertEquals(listOf(0, 1, 2), rows)
    }
    @Test fun subtitleAndControlsMaskDoNotReassignVisibleComments() {
        val items = List(8) { item(DanmakuMode.SCROLL) }
        val layout = DanmakuLayout(items, 8500, true, emptyList(), 12) { 80f }
        fun rows(now: Long, first: Int, end: Int) = buildList<Int> {
            layout.forEachVisible(now, 800f, 8, 8, first, end) { _, lane, _ -> add(lane) }
        }
        assertEquals((0..7).toList(), rows(100, 0, 8))
        assertEquals((2..4).toList(), rows(200, 2, 5))
        assertEquals((0..7).toList(), rows(300, 0, 8))
    }
}
