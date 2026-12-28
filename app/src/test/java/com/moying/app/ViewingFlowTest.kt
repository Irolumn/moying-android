package com.moying.app

import org.junit.Assert.*
import org.junit.Test

class ViewingFlowTest {
    private val show = Movie("tvbox:A:1", "庆余年第二季", "电视剧", "2024", "中国", "", "", "", "", "", "", 18, 0)
    private fun lines(vararg names: String) = listOf(PlaybackRoute("main", "原声",
        names.mapIndexed { i, name -> Episode(i + 1, name, "video-" + i) }))
    private val midway = WatchHistory(show.id, 2, 500_000, 1_200_000, 1, "main", 12)
    private val finished = midway.copy(positionMillis = 1_200_000)

    @Test fun trackingCountsMainEpisodesEvenWhenPreviewIsReplaced() {
        val old = lines("第16集", "第17集", "第18集预告")
        assertFalse(hasNewMainEpisode(show, old, show, lines("第16集", "第17集", "番外", "第18集上")))
        assertTrue(hasNewMainEpisode(show, old, show, lines("第16集", "第17集", "第18集")))
        assertFalse(hasNewMainEpisode(show, old, show.copy(id = "tvbox:B:1"), lines("第17集", "第18集")))
        assertFalse(hasNewMainEpisode(show, old, show, lines("第17集", "第18集", "第18集")))
    }

    @Test fun resumeUsesPublicNumberWithoutSkippingMissingOrUnfinishedEpisodes() {
        val reels = lines("预告", "第12集", "第14集", "番外", "第13集")
        assertNull(nextMainEpisode(show, reels, midway))
        assertEquals(5, nextMainEpisode(show, reels, finished)?.episode)
        assertEquals(13, nextMainEpisode(show, reels, finished)?.displayEpisode)
        assertNull(nextMainEpisode(show, lines("预告", "12", "14"), finished))
        assertNull(nextMainEpisode(show, lines("预告", "12", "第13集上", "第13集下"), finished))
    }

    @Test fun searchUnderstandsSeasonEpisodeAndLanguage() {
        val q = parseFilmQuery("庆余年2 第8集")
        assertEquals("庆余年", q.keyword)
        assertEquals(2, q.season)
        assertEquals(8, q.episode)
        val reels = lines("预告", "第08集", "第09集")
        assertEquals(2, q.episodeTarget(show, reels, null)?.episode)
        assertNull(q.episodeTarget(show.copy(title = "庆余年第一季"), reels, null))
        assertNull(q.episodeTarget(show, lines("07", "预告", "09"), null))
        assertEquals(8, parseFilmQuery("庆余年 第二季 第八集").episode)
        val shanghai = parseFilmQuery("繁花 沪语")
        assertTrue(shanghai.accepts(show.copy(title = "繁花（沪语版）")))
        assertFalse(shanghai.accepts(show.copy(title = "繁花 国语版")))
    }

    @Test fun initialSuggestionsAndPasteStayLocal() {
        val q = parseFilmQuery("zHz")
        assertEquals(7, q.suggestionRank(show.copy(title = "甄嬛传")) { "zhc" })
        assertEquals(0, q.suggestionRank(show.copy(title = "ZHZ")))
        assertEquals("繁花", sharedFilmTitle("复制打开App 看《繁花》 https://example.org/video"))
        assertEquals("庆余年2", sharedFilmTitle("朋友推荐 #庆余年2 #电视剧 https://example.org"))
        assertEquals("", sharedFilmTitle("复制这段链接 https://example.org/?token=test"))
    }

    @Test fun mealUsesMeasuredTimeAndDoesNotGuessUnknownDuration() {
        val short = MealPick(show, midway, false)
        val full = MealPick(show, midway.copy(positionMillis = 0), true)
        val unknown = MealPick(show, null, false)
        val all = listOf(full, short, unknown)
        assertNull(unknown.remaining)
        assertEquals(listOf(short), mealCandidates(all, 15))
        assertEquals(listOf(full, short), mealCandidates(all, 30))
        assertEquals(all, mealCandidates(all, 0))
        assertEquals(listOf(unknown), mealCandidates(listOf(unknown), 15))
    }
}
