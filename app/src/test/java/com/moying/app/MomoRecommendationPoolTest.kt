package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MomoRecommendationPoolTest {
    private val home = HomeState.CatalogKey("a", CatalogRecommend, "")
    private val pool = MomoRecommendationPool(CatalogRecommend)
    private fun movie(id: String) = Movie(id, id, "电影", "2026", "", "", "", "", "", "", "", 1, 0L)

    @Test fun twoWatchedSearchMatchesAndFilteredPagesDoNotReplaceDailyPicks() {
        val titles = listOf("南风", "青山", "东海", "北岸", "长安").map(::movie)
        pool.navigate(home)
        pool.publish(home, titles)
        val search = home.copy(query = "南风")
        pool.navigate(search)
        pool.publish(search, titles.take(2))
        val picks = AiDailyPicksLogic.selectThreeCandidates(
            pool.movies, setOf("南风", "青山"), emptySet(), emptyList(),
            RecommendationFeedbackSnapshot(), emptyList(), hourOfDay = 12,
        )
        assertEquals(setOf("东海", "北岸", "长安"), picks.map { it.id }.toSet())
        val filtered = home.copy(filters = mapOf("year" to "2025"))
        pool.navigate(filtered)
        pool.publish(filtered, emptyList())
        assertEquals(titles, pool.movies)
        pool.navigate(home)
        pool.publish(home, titles.takeLast(2))
        assertEquals(titles.takeLast(2), pool.movies)
    }

    @Test fun sourceAndRevisionChangesInvalidateThePoolAndRejectLatePages() {
        pool.navigate(home)
        pool.publish(home, listOf(movie("旧片")))
        val active = home.copy(sourceId = "b", category = "电影", query = "新片", filters = mapOf("year" to "2026"))
        pool.navigate(active)
        pool.publish(home, listOf(movie("迟到的旧片")))
        assertTrue(pool.movies.isEmpty())
        val fresh = pool.homeKey(active)
        assertEquals(home.copy(sourceId = "b"), fresh)
        pool.publish(fresh, listOf(movie("新片")))
        assertEquals(listOf("新片"), pool.movies.map { it.id })
        pool.navigate(active.copy(revision = 1))
        pool.publish(fresh, listOf(movie("过期")))
        assertTrue(pool.movies.isEmpty())
    }
}
