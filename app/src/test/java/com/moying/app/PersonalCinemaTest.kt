package com.moying.app

import org.junit.Assert.*
import org.junit.Test

class PersonalCinemaTest {
    @Test fun suggestionsDeduplicateAudioEditionsButRetainSeasonsAndYears() {
        val first = Movie("a", "远山第一季粤语", "剧集", "2026", "", "", "", "", "", "", "", 8, 0L)
        val otherAudio = first.copy(id = "b", title = "远山第一季国语")
        val second = first.copy(id = "c", title = "远山第二季粤语")
        val remake = first.copy(id = "d", year = "2020")
        val titles = listOf(first, otherAudio, second, remake)
        fun picks(seen: Set<Pair<String, String>>) = AiDailyPicksLogic.selectThreeCandidates(
            titles, emptySet(), seen, emptyList(), RecommendationFeedbackSnapshot(), emptyList()
        ).map { it.id }
        assertEquals(listOf("a", "c", "d"), picks(emptySet()))
        assertEquals(listOf("c", "d"), picks(setOf(otherAudio.recommendationTitleKey())))
    }

    @Test fun shortWindowUsesKnownRemainingTimeAndSkipsCompletedEpisodes() {
        val h = WatchHistory("m", 2, 600_000L, 1_800_000L, 0L)
        assertTrue(fitsCinemaBreak(h))
        assertFalse(fitsCinemaBreak(h.copy(durationMillis = h.durationMillis + 1)))
        assertFalse(fitsCinemaBreak(h.copy(durationMillis = 0L)))
        assertFalse(fitsCinemaBreak(h.copy(positionMillis = 1_799_999L)))
        assertFalse(fitsCinemaBreak(h.copy(positionMillis = 0L)))
    }

    @Test fun lightPicksDoNotIncludeHorrorComedies() {
        val movie = Movie("m", "电影", "电影", "", "", "喜剧", "", "", "", "", "", 1, 0L)
        assertTrue(movie.isLightCinemaPick())
        assertFalse(movie.copy(genres = "喜剧,恐怖").isLightCinemaPick())
        assertFalse(movie.copy(genres = "").isLightCinemaPick())
    }

    @Test fun searchFindsNestedSettingsAndSkipsDisabledUpdateRoutes() {
        assertEquals(SettingsSubpage.MOMO, matchCinemaSettings("deepseek", true).single().page)
        assertEquals(SettingsSubpage.STYLE_PACKS, matchCinemaSettings("墨映周刊", true).single().page)
        assertEquals("解码与内核", matchCinemaSettings("硬解", true).single().title)
        assertEquals(SettingsTab.STORAGE_ABOUT, matchCinemaSettings("备份", true).single().tab)
        assertTrue(matchCinemaSettings("镜像", false).isEmpty())
        assertTrue(matchCinemaSettings("镜像", true).isNotEmpty())
    }

    @Test fun bottomDockReadingVeilStaysSheerForLiquidGlass() {
        Theme.applyAppearance(dark = false, stylePack = AppStylePack.JOURNAL)
        assertTrue("Light ReadingVeil must stay sheer (<= 0.22f)", Theme.NavGlass.ReadingVeil.alpha <= 0.22f)
        Theme.applyAppearance(dark = true, stylePack = AppStylePack.ORIGINAL)
        assertTrue("Dark ReadingVeil must stay sheer (<= 0.22f)", Theme.NavGlass.ReadingVeil.alpha <= 0.22f)
    }
}
