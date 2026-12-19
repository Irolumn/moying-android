package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HomeDiscoveryTest {
    private fun film(id: String, category: String = "电影", poster: String = "cover") = Movie(
        id = id, title = "影片$id", category = category, year = "2025", region = "",
        genres = "", score = "", status = "", poster = poster, backdrop = "", synopsis = "",
        episodeCount = 1, durationMillis = 0L,
    )

    @Test
    fun spotlightPreservesRankingAndLearnsFromViewingChoices() {
        val show = film("A", "综艺")
        val movie = film("B")
        val choices = listOf(show, movie, show, film("C"))
        val feedback = RecommendationFeedbackSnapshot(dismissedMovieIds = setOf("C"))
        assertEquals(listOf(movie, show), selectSpotlightFilms(choices, emptyList(), feedback))
        assertEquals(listOf(show, movie), selectSpotlightFilms(choices, listOf(show), feedback))
    }

    @Test
    fun spotlightHandlesSingleDirectLinkAndPrefersAvailableArtwork() {
        val local = film("one", poster = "")
        val other = film("two", poster = "").copy(backdrop = "backdrop")
        val feedback = RecommendationFeedbackSnapshot()
        assertEquals(listOf(local), selectSpotlightFilms(listOf(local), emptyList(), feedback))
        assertEquals(listOf(other), selectSpotlightFilms(listOf(local, other), emptyList(), feedback))
        val catalog = (1..8).map { film(it.toString()) }
        assertEquals(catalog.take(5), selectSpotlightFilms(catalog, emptyList(), feedback))
    }

    @Test
    fun compactResumePrioritizesEpisodeAndRemainingTimeWithoutInventingDuration() {
        val series = film("S").copy(episodeCount = 20)
        val seen = WatchHistory("S", 8, 161_000L, 1_466_000L, 1L)
        assertEquals("第8集 · 剩 21:45", resolveResumeSubtitle(series, seen, compact = true))
        assertEquals(
            "第8集 · 已看 02:41",
            resolveResumeSubtitle(series, seen.copy(durationMillis = 0L), compact = true),
        )
    }

    @Test
    fun ratingsAndBadgesDiscardProviderPlaceholders() {
        for (placeholder in listOf("", "0.0", "0", "暂无", "NaN", "Infinity", "10.5")) {
            assertEquals("", homePosterScore(placeholder))
        }
        assertEquals("8.5", homePosterScore(" 8.5000 "))
        assertEquals("10.0", homePosterScore("10"))
        assertEquals("", homePosterStatus("更新至正片"))
        assertEquals("更新至13集", homePosterStatus("更新至13集"))
        assertEquals("4K HDR", homePosterStatus("4K HDR"))
    }

    @Test
    fun retryTakesPrecedenceOverEmptyResultsOnFailure() {
        val recovery = discoveryRecovery(true, "海", true, false, true)
        assertEquals(DiscoveryAction.RETRY, recovery.primary)
        assertEquals(DiscoveryAction.SOURCES, recovery.secondary)
    }

    @Test
    fun filteredSearchOffersResetBeforeClearingKeywords() {
        val recovery = discoveryRecovery(false, "海", true, false, true)
        assertEquals(DiscoveryAction.RESET_FILTERS, recovery.primary)
        assertEquals(DiscoveryAction.CLEAR_QUERY, recovery.secondary)
    }

    @Test
    fun emptySearchOnlyOffersAggregationIfOtherSourcesExist() {
        val multiple = discoveryRecovery(false, "海", false, false, true)
        val single = discoveryRecovery(false, "海", false, false, false)
        assertEquals(DiscoveryAction.SEARCH_ALL, multiple.primary)
        assertEquals(DiscoveryAction.CLEAR_QUERY, single.primary)
    }

    @Test
    fun firstLaunchAndEmptyChannelHaveDifferentWaysForward() {
        val first = discoveryRecovery(false, "", false, true, false)
        val empty = discoveryRecovery(false, "", false, false, false)
        assertEquals(DiscoveryAction.ADD, first.primary)
        assertNull(first.secondary)
        assertEquals(DiscoveryAction.SOURCES, empty.primary)
        assertEquals(DiscoveryAction.REFRESH, empty.secondary)
    }
}
