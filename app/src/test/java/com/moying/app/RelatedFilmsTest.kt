package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Test

class RelatedFilmsTest {
    @Test fun matchGenresAndDropDuplicateSources() {
        val film = Movie("1", "A", "电影", "2025", "", "喜剧", "", "", "", "", "", 1, 0)
        val items = listOf(film.copy(id = "2"), film.copy(id = "3", title = "B", genres = "历史"),
            film.copy(id = "4", title = "C"), film.copy(id = "5", title = "C"))
        assertEquals(listOf("4", "3"), relatedFilms(film, items).map { it.id })
    }
}
