package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Test

class HomeRecommendationsTest {
    private fun movie(id: String) = Movie(id, id, "电影", "2026", "", "", "", "", "", "", "", 1, 0L)

    @Test fun refreshPrefersUnseenMoviesWithoutDroppingTitles() {
        val movies = listOf("a", "b", "c", "d").map(::movie)
        assertEquals(listOf("b", "d", "a", "c"),
            mixHomeRecommendations(movies, setOf("a", "c")).map { it.id })
        assertEquals(movies, mixHomeRecommendations(movies))
    }

    @Test fun shortListsStillChangeTheirFirstPoster() {
        val movies = listOf(movie("a"), movie("b"))
        assertEquals(movies.reversed(), mixHomeRecommendations(movies, setOf("a", "b")))
        assertEquals(emptyList<Movie>(), mixHomeRecommendations(emptyList(), setOf("a")))
    }
}
