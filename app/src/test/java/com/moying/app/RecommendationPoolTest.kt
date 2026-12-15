package com.moying.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.net.SocketTimeoutException

class RecommendationPoolTest {
    private val now = 1_797_000_000_000L
    private fun film(id: String, title: String = id, year: String = "2025") =
        Movie(id, title, "电影", year, "", "悬疑", "", "", "", "", "", 1, 3_600_000L)

    @Test fun normalizeOnlyFormattingLanguageQualityAndMatchingYear() {
        val key = "长安" to "2025"
        assertEquals(key, recommendationIdentity(" 长 安（２０２５）[国语][1080P] ", ""))
        assertEquals(key, recommendationIdentity("长安粤语版", "2025年"))
        assertEquals("a b" to "2025", recommendationIdentity("Ａ   B【4K】", "2025"))
        assertNotEquals(key, recommendationIdentity("长安", "2020"))
        assertNotEquals(key, recommendationIdentity("长安（2020）", "2025"))
        assertNotEquals(key, recommendationIdentity("长安（导演剪辑版）", "2025"))
        assertNotEquals(key, recommendationIdentity("长安 第二季", "2025"))
        assertNotEquals(key, recommendationIdentity("长安", ""))
        assertEquals("(1984)" to "", recommendationIdentity("（1984）", ""))
        val movie = film("b", "长安[国语]")
        assertEquals("长安[国语]", movie.catalogTitleKey().first)
        val feedback = RecommendationFeedbackSnapshot(dismissedTitleKeys = setOf("长安|2025"))
        assertTrue(feedback.isDismissed(movie))
        assertFalse(feedback.isDismissed(movie.copy(year = "2010")))
    }

    @Test fun onlyDistinctCmsEndpointsAreQueriedWithRecentFailuresExcluded() {
        fun source(id: String) = TvBoxSource(id, id, "https://$id.example")
        val sources = listOf(source("home"), source("home").copy(id = "alias"), source("x"), source("x").copy(id = "x2"),
            source("local"), source("playlist").copy(format = "m3u"), source("rule").copy(format = "xbpq"),
            source("empty").copy(api = ""), source("bad"), source("y"), source("z"))
        val checks = mapOf(
            "bad" to SourceCheckResult("bad", SourceAvailability.FAILED, 10, "", now),
            "y" to SourceCheckResult("y", SourceAvailability.AVAILABLE, 20, "", now),
        )
        val history = listOf(WatchHistory("tvbox:z:42", 1, 30_000L, 3_600_000L, now))
        fun queries(batch: Int, current: String = "home") = companionQueries(current, sources, history, checks, batch, now)
        assertTrue(queries(1, "local").isEmpty())
        assertTrue(queries(1, "missing").isEmpty())
        assertEquals(listOf("z", "y"), queries(1).map { it.sourceId })
        assertEquals(listOf("x", "z"), queries(2).map { it.sourceId })
        assertEquals(Catalog.FirstPage + 1, queries(2).last().page)
        assertTrue((1..8).flatMap { queries(it) }.all { it.channelId == CatalogRecommend && it.filters.isEmpty() })
        assertEquals(setOf("x", "y", "z"), (1..8).flatMap { queries(it) }.map { it.sourceId }.toSet())
        assertEquals(listOf("bad"), companionQueries("home", listOf(source("home"), source("bad")),
            emptyList(), checks, 1, now + 1_800_001L).map { it.sourceId })
    }

    @Test fun categorySupplementsRotateSubtypesAndBoundPageDepth() {
        val options = listOf(CatalogOption("a", "喜剧"), CatalogOption("b", "科幻"))
        val directory = SourceCatalog(listOf(CatalogChannel("1", "电影")),
            mapOf("1" to listOf(CatalogFacet(CatalogSubtype, "类型", options))))
        val queries = (1..7).map { categoryQueries("home", directory, it, emptyList()).single() }
        assertEquals(listOf("a", "b", "a"), queries.take(3).map { it.filters[CatalogSubtype] })
        assertEquals(listOf(0, 0, 1, 1, 2, 2, 0), queries.map { it.page - Catalog.FirstPage })
        assertTrue(categoryQueries("home", SourceCatalog.Recommendation, 1, emptyList()).isEmpty())
    }

    private val queries = listOf("a", "b", "c").map { SupplementQuery(it, CatalogRecommend) }

    @Test fun dedupBeforeQuotaAndAlternateSources() = runBlocking {
        val called = mutableListOf<String>()
        val result = loadSupplements(queries, listOf(film("home", "长安")), 2) {
            called.add(it.sourceId)
            when (it.sourceId) {
                "a" -> listOf(film("copy", "长安（国语）"), film("一"), film("二"), film("三"))
                else -> listOf(film("alias", "二[4k]"), film("四"), film("remake", "长安", "2024"))
            }
        }
        assertEquals(setOf("a", "b"), called.toSet())
        assertEquals(listOf("一", "四", "二", "remake"), result.map { it.id })
    }

    @Test fun timeoutKeepsSiblingAndCancellationPropagates() = runBlocking {
        val result = loadSupplements(queries, emptyList(), 2) {
            if (it.sourceId == "a") throw SocketTimeoutException()
            listOf(film("ok"))
        }
        assertEquals(listOf(film("ok")), result)
        try {
            loadSupplements(queries, emptyList(), 2) { throw CancellationException("page changed") }
            fail("Cancelled requests must not publish a stale page")
        } catch (_: CancellationException) {
            // Expected when the user changes source, disables the switch or leaves the page.
        }
    }

    @Test fun disablingRemoteEvenDuringDragKeepsMainAndUndoCannotReviveIt() {
        val page = (1..12).map { film("m$it") }
        val local = film("local")
        val remote = film("remote", "长安（国语）")
        val feedback = RecommendationFeedbackSnapshot()
        fun order(raw: List<Movie>, extras: List<Movie>, old: FeedResult? = null) =
            orderFeed(FeedKey(1, RecommendationMode.FOR_YOU, 0), raw, extras, old, Int.MAX_VALUE,
                ViewingProfile(emptyList(), emptyList(), emptyMap()), feedback, emptySet(), emptyList(), now)
        val original = order(page, listOf(local))
        val enriched = order(page, listOf(local, remote), original)
        assertEquals(original.items, enriched.items.dropLast(1))
        assertEquals(remote, enriched.items.last().movie)
        val next = page + film("primary", "长安") + film("m13")
        val paged = order(next, listOf(local, remote), enriched)
        assertEquals(enriched.items.size + 1, paged.items.size)
        val off = order(next, listOf(local), paged)
        assertEquals((next + local).toSet(), off.items.map { it.movie }.toSet())
        val feed = HomeFeed()
        feed.result = off
        feed.restoreOrder(paged, feedback)
        assertEquals(off, feed.result)
    }
}
