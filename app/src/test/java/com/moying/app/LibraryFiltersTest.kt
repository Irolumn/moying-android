package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryFiltersTest {
    private fun film(id: String, title: String, cast: String = "", director: String = "") =
        Movie(id, title, "", "", "", "", "", "", "", "", "", 1, 60_000, director = director, cast = cast)

    private val first = film("a", "雾中", cast = "阿尔·法")
    private val second = film("b", "New Film", director = "阿尔 法")
    private val third = film("c", "春日")
    private val films = listOf(first, second, third)

    @Test
    fun historyRespectsBucketBoundariesAndDoesNotMutateSourceOrder() {
        val entries = listOf(100L, 40L, 39L).mapIndexed { index, time ->
            val movie = films[index]
            movie to WatchHistory(movie.id, 1, 1000, 60_000, time)
        }
        val all = groupLibraryHistory(entries, " ", 100, 40)
        assertEquals(HistoryDateBucket.entries.toList(), all.map { it.first })
        assertEquals(entries.take(2), groupLibraryHistory(entries, "阿尔法", 100, 40).flatMap { it.second })
        assertTrue(groupLibraryHistory(entries, "不存在", 100, 40).isEmpty())
        assertEquals(entries, groupLibraryHistory(entries, "", 100, 40).flatMap { it.second })
    }

    private fun filtered(filter: String, query: String? = null) =
        filterLibraryFavorites(
            films,
            filter,
            query,
            setOf("b"),
            listOf(CustomCollection("one", "想看", listOf("a"), 0)),
            mapOf("a" to WatchStatusGroup.WANT, "b" to WatchStatusGroup.COMPLETED),
        )

    @Test
    fun searchCoversAllFavoritesAndCancelRestoresSelectedFolder() {
        assertEquals(listOf(first), filtered("COL:one"))
        assertEquals(listOf(second), filtered("COL:one", " newfilm "))
        assertEquals(listOf(second, first), filtered("COL:one", "阿尔法"))
        assertEquals(listOf(second, first, third), filtered("COL:one", ""))
        assertEquals(listOf(first), filtered("COL:one", null))
        assertTrue(filtered("COL:missing").isEmpty())
        assertEquals(listOf(second), filtered("UPDATED"))
        assertEquals(listOf(second), filtered("STATUS:completed"))
        assertEquals(listOf("a", "b", "c"), films.map { it.id })
    }

    @Test
    fun journalSnapshotUsesEncodedLengthAndRejectsInvalidEntries() {
        val snapshot = mutableMapOf<String, Any>(
            "3:a:b:route:1" to "50/100",
            "3:a:b:route:alt:8" to "50/100",
            "1:a::4" to "50/100",
            "1:a:line:5" to "0/100",
            "1:a:line:9" to 1,
            "1:a:line:-1" to "50/100",
            "2147483647:a:line:8" to "50/100",
            "99:bad:1" to "50/100",
            "1:a:10" to "50/100",
        )
        assertEquals(mapOf("a:b" to 8, "a" to 4), highestEpisodesFromSnapshot(snapshot))
        snapshot.remove("3:a:b:route:alt:8")
        assertEquals(mapOf("a:b" to 1, "a" to 4), highestEpisodesFromSnapshot(snapshot))
        snapshot.clear()
        assertTrue(highestEpisodesFromSnapshot(snapshot).isEmpty())
    }
}
