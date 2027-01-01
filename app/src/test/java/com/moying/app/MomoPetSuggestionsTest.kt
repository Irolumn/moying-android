package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MomoPetSuggestionsTest {
    private val show = Movie(
        id = "src:1", title = "春日谜案", category = "电视剧", year = "2026", region = "大陆",
        genres = "悬疑", score = "8", status = "已完结", poster = "", backdrop = "", synopsis = "",
        episodeCount = 16, durationMillis = 2_400_000, cast = "张小雨,林风",
    )

    private fun watched(movie: Movie) =
        WatchHistory(movie.id, 1, 1_030_000, 2_400_000, System.currentTimeMillis(), publishedEpisode = 7) to movie

    @Test fun noPublicHistoryStaysQuiet() {
        val privateItems = listOf(
            show.copy(id = "device:7"), show.copy(status = "直播"), show.copy(title = "https://x.invalid"),
        )
        val stale = watched(show).first.copy(watchedAt = 1L)
        for (records in listOf(emptyList(), privateItems.map(::watched), listOf(stale to show))) {
            assertNull(petSuggestion(records, listOf(show), emptyList(), RecommendationFeedbackSnapshot(), true, emptySet(), 0))
        }
    }

    @Test fun chatUsesPublishedEpisodeAndActualTimeWithoutPersistingTitle() {
        val history = listOf(watched(show))
        fun chat(last: String) = petSuggestion(
            history, emptyList(), emptyList(), RecommendationFeedbackSnapshot(), false, setOf(last), Int.MIN_VALUE,
        )
        val bubble = requireNotNull(chat(""))
        assertNull(bubble.movie)
        assertTrue("《春日谜案》" in bubble.text && "第7集" in bubble.text)
        assertTrue("第7集 17:10" in bubble.prompt)
        assertTrue(bubble.key.matches(Regex("chat:[a-f0-9]{1,8}")))
        assertNull(chat(bubble.key))
        val next = history.single().first.copy(publishedEpisode = 8)
        val topic = petSuggestion(listOf(next to show), emptyList(), emptyList(), RecommendationFeedbackSnapshot(),
            false, setOf(bubble.key, "film:1"), 0)
        assertTrue(topic?.text?.contains("第8集") == true)
    }

    @Test fun onlyRealRelatedAndAllowedFilmsSurviveAndLastPickIsSkipped() {
        fun film(name: String, genre: String) = show.copy(id = name, title = name, genres = genre, cast = "")
        val allowed = film("南风", "喜剧").copy(cast = "林风")
        val catalog = listOf(
            show, show.copy(id = "other", title = "春日谜案（国语）"), film("无关", "纪录片"),
            film("已屏蔽", "悬疑"), film("本地", "悬疑").copy(id = "device:2"),
            film("新闻", "悬疑").copy(status = "直播"), film("避开", "悬疑,恐怖"),
            film("少看", "悬疑,科幻"), allowed,
        )
        val memory = AiMemoryItem("m", AiMemoryCategory.TASTE, "不看恐怖片")
        val feedback = RecommendationFeedbackSnapshot(dismissedMovieIds = setOf("已屏蔽"), dislikedGenres = mapOf("科幻" to 1))
        fun pick(previous: String) = requireNotNull(
            petSuggestion(listOf(watched(show)), catalog, listOf(memory), feedback, true, setOf(previous), 0),
        )
        val result = pick("")
        assertEquals(allowed, result.movie)
        assertTrue("林风" in result.text && "《南风》" in result.text)
        assertTrue(result.key.matches(Regex("film:[a-f0-9]{1,8}")))
        assertNull(pick(result.key).movie)
    }
}
