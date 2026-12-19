package com.moying.app

import org.junit.Assert.*
import org.junit.Test

class SearchResultsTest {
    private fun movie(id: String, title: String, cast: String = "") =
        Movie(id, title, "", "", "", "", "", "", "", "", "", 1, 0L, cast = cast)

    @Test fun suggestionsAreUniqueBoundedAndPreserveSourceOrder() {
        val list = listOf(movie("1", "  "), movie("2", "Test"), movie("3", " test ")) +
            (4..12).map { movie(it.toString(), "海岸 $it") }
        assertEquals(listOf("2", "4", "5", "6", "7", "8"), discoveryTitles(list).map { it.id })
        assertTrue(discoveryTitles(emptyList()).isEmpty())
    }

    @Test fun aggregationOnlyRestartsForTheLatestUnsatisfiedQuery() {
        assertTrue(shouldRefreshAggregation("海岸", "海岸", 0, false))
        assertFalse(shouldRefreshAggregation("海", "海岸", 0, false))
        assertFalse(shouldRefreshAggregation("", "", 0, false))
        assertFalse(shouldRefreshAggregation("海岸", "海岸", 1, false))
        assertFalse(shouldRefreshAggregation("海岸", "海岸", 0, true))
    }

    @Test fun libraryKeepsProgressForDuplicatesAndRanksBeforeTruncation() {
        val castHit = movie("a", "秋天", "阿海")
        val titleHit = movie("b", "阿海的日记")
        val record = WatchHistory("a", 1, 30_000, 90_000, 123)
        val hits = resolveLocalLibrarySearchHits(
            " 阿海 ", listOf(record), listOf(castHit, titleHit), { castHit },
        )
        assertEquals(listOf("b", "a"), hits.map { it.movie.id })
        assertSame(record, hits.last().history)
        assertEquals(listOf(titleHit), resolveCurrentSourceSearchHits(listOf(castHit, titleHit), "阿海", 1))
    }
}
