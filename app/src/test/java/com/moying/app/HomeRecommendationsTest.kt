package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeRecommendationsTest {
    private fun movie(id: String) = Movie(id, id, "电影", "2026", "", "", "", "", "", "", "", 1, 0L)

    @Test fun localPreferencesPromoteNewTitlesWithoutLosingOtherGenresOrRemakes() {
        val favorite = movie("saved").copy(genres = "动画、冒险")
        val watched = movie("seen").copy(genres = "动作")
        val adventure = movie("new").copy(genres = "冒险")
        val remake = watched.copy(id = "remake", year = "1999")
        val other = movie("other")
        val page = listOf(watched, other, favorite, remake, adventure)
        assertEquals(page, rankHomePage(page, emptyList(), emptyList()))
        val ranked = rankHomePage(page, listOf(watched), listOf(favorite))
        assertEquals(listOf(adventure, remake, other, watched, favorite), ranked)
        assertEquals(page.toSet(), mixHomeRecommendations(ranked).toSet())
    }

    @Test fun refreshPrefersUnseenMoviesWithoutDroppingTitles() {
        val movies = listOf("a", "b", "c", "d").map(::movie)
        assertEquals(listOf("b", "d", "a", "c"),
            mixHomeRecommendations(movies, listOf("a", "c")).map { it.id })
        assertEquals(movies, mixHomeRecommendations(movies))
    }

    @Test fun shortListsStillChangeTheirFirstPoster() {
        val movies = listOf(movie("a"), movie("b"))
        val refreshed = mixHomeRecommendations(movies, listOf("a", "b"))
        assertEquals(movies.reversed(), refreshed)
        assertEquals(movies, mixHomeRecommendations(movies, refreshed.map { it.id }))
        assertEquals(emptyList<Movie>(), mixHomeRecommendations(emptyList(), listOf("a")))
    }
}
