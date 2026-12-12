package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeRecommendationsTest {
    private fun movie(id: String) = Movie(id, id, "电影", "2026", "", "", "", "", "", "", "", 1, 0L)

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
