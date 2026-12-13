package com.moying.app

import org.junit.Assert.*
import org.junit.Test

class RecommendationEngineTest {
    private val now = 1_797_000_000_000L
    private val day = 86_400_000L
    private val empty = RecommendationFeedbackSnapshot()
    private val cold = ViewingProfile(emptyList(), emptyList(), emptyMap())
    private fun film(id: String, genre: String = "悬疑") =
        Movie(id, id, "电影", "2026", "", genre, "", "", "", "", "", 1, 3_600_000L)

    private fun order(
        raw: List<Movie>, extras: List<Movie> = emptyList(), previous: FeedResult? = null,
        locked: Int = 0, feedback: RecommendationFeedbackSnapshot = empty,
        impressions: Set<Pair<String, String>> = emptySet(), last: List<String> = emptyList(),
        mode: RecommendationMode = RecommendationMode.FOR_YOU,
    ) = orderFeed(FeedKey(1, mode, 0), raw, extras, previous, locked, cold, feedback, impressions, last, now)

    @Test fun viewingTimeOverridesSeekAndRecentCompletedEpisodesWeighMore() {
        val films = listOf("seek", "partial", "complete", "following", "old", "legacy").map { film(it).copy(episodeCount = 12) }
        val records = films.map { movie ->
            WatchHistory(movie.id, if (movie.id == "following") 4 else 1, 3_600_000L, 3_600_000L,
                if (movie.id == "old") now - 42 * day else now) to movie
        }
        val days = listOf(DailyWatchBucket("2026-01-01", 0, movies = mapOf(
            "seek" to 6L, "partial" to 100L, "complete" to 3400L, "following" to 3600L, "old" to 3400L)))
        val w = viewingProfile(records, days, emptyList(), empty, now).weights
        assertFalse("seek" in w)
        assertTrue(w.getValue("following") > w.getValue("complete"))
        assertTrue(w.getValue("complete") > w.getValue("partial"))
        assertTrue(w.getValue("complete") > w.getValue("old"))
        assertTrue(w.getValue("legacy") < w.getValue("complete"))
        assertTrue(viewingProfile(emptyList(), days, emptyList(), empty, now).watched.isEmpty())
    }

    @Test fun sourceCountersAndTimestampsAffectTrendingWithoutInventingMissingHeat() {
        val hot = film("hot").copy(year = "2008", weeklyHits = 70_000)
        val recent = film("new").copy(updatedAtMillis = now - day)
        assertEquals("hot", order(listOf(recent, hot), mode = RecommendationMode.TRENDING).items.first().movie.id)
        assertEquals(0f, film("no-data").heatBonus(now), 0f)
        assertTrue(recent.heatBonus(now) > 0f)
        assertEquals(now, parseUpdateTime((now / 1000).toString()))
        assertEquals(now, parseUpdateTime(now.toString()))
        assertTrue(parseUpdateTime("2025-09-30 11:35:46") > 0L)
        assertEquals(0L, parseUpdateTime("不详"))
    }

    @Test fun sparseCatalogStillGetsEveryTitleAndUsesAllFiveLanesWhenPossible() {
        val favorites = listOf(film("fav"))
        val profile = ViewingProfile(emptyList(), favorites, emptyMap())
        val pool = (1..24).map { film("p$it") } +
            (1..8).map { film("c$it", "音乐").copy(year = "2001", score = "8.6") } +
            (1..16).map { film("h$it", "历史").copy(weeklyHits = 20000) }
        val picks = personalPicks(pool, profile, empty, now, 2026, 23, 0)
        assertEquals(pool.size, picks.size)
        assertEquals(pool.toSet(), picks.map { it.movie }.toSet())
        val first = picks.take(20)
        assertEquals(9, first.count { it.reason?.startsWith("收藏同类") == true })
        assertEquals(4, first.count { it.reason == "片源热播" })
        assertEquals(3, first.count { it.reason == "高分经典" })
        assertEquals(3, first.count { it.reason == "探索新题材" })
        assertEquals(1, first.count { it.reason == "随机发现" })
        assertEquals(1, order(listOf(film("only"))).items.size)
    }

    @Test fun appendAndSupplementNeverMoveVisibleCardsOrDuplicateRemakesFromOtherSources() {
        val page = (1..10).map { film("m$it") }
        val extra = listOf(film("different-id").copy(title = "m3"), film("new", "动作"))
        val first = order(page)
        val enriched = order(page, extra, first, locked = 6)
        assertEquals(first.items.take(6), enriched.items.take(6))
        assertEquals(11, enriched.items.size)
        val more = order(page + film("new") + film("top").copy(weeklyHits = 9000), extra, enriched)
        assertEquals(enriched.items, more.items.take(11))
        assertEquals(12, more.items.size)
        assertEquals("top", more.items.last().movie.id)
        val removed = order(page, extra, enriched, feedback = empty.copy(dismissedMovieIds = setOf("m1")))
        assertEquals(enriched.items.filterNot { it.movie.id == "m1" }, removed.items)
    }

    @Test fun undoRestoresPositionWithoutLosingNewPages() {
        val page = listOf(film("a"), film("b"), film("c"))
        val original = order(page)
        val feed = HomeFeed()
        val feedback = empty.copy(dismissedMovieIds = setOf("b"))
        feed.result = order(page + film("d"), previous = original, feedback = feedback)
        feed.restoreOrder(original, empty)
        assertEquals(original.items + FeedPick(film("d")), feed.result!!.items)
        assertEquals(4, feed.result!!.count)
        feed.newBatch()
        feed.restoreOrder(original, empty)
        assertNull(feed.result)
    }

    @Test fun impressionsFadeBehindFreshChoicesAndTinyBatchesCanRotate() {
        val page = listOf(film("a"), film("b"), film("c"))
        val seen = page.take(2).mapTo(hashSetOf()) { it.recommendationTitleKey() }
        assertEquals("c", order(page, impressions = seen).items.first().movie.id)
        assertEquals("b", order(page.take(2), last = listOf("a","b")).items.first().movie.id)
    }

    @Test fun dismissalAlsoAppliesToDetailsButGenrePenaltyAgesOut() {
        val dismissed = film("dismissed")
        val feedback = empty.copy(dismissedTitleKeys = setOf("dismissed|2026"),
            dislikedGenres = mapOf("悬疑" to 2), genreUpdatedAt = mapOf("悬疑" to now))
        assertEquals(1, feedback.aged(now + 14 * day).dislikedGenres["悬疑"])
        val later = feedback.aged(now + 30 * day)
        assertTrue(later.dislikedGenres.isEmpty())
        assertTrue(later.isDismissed(dismissed.copy(id = "other-source")))
        assertEquals(listOf(film("keep")), relatedFilms(film("base"), listOf(dismissed, film("keep")), later))
    }

    @Test fun similarRequiresActualAffinityAndBoundsSparseAutomaticPagination() {
        val anchor = film("anchor")
        val other = film("other", "喜剧").copy(score = "9.6")
        val pool = listOf(anchor.copy(score = "9.9"), other, film("match"))
        val mode = RecommendationMode.SIMILAR
        val first = order(pool, mode = mode)
        assertEquals(listOf("match"), first.items.map { it.movie.id })
        val second = order(pool + film("d", "动作"), previous = first, mode = mode)
        val third = order(pool + film("d", "动作") + film("e", "动画"), previous = second, mode = mode)
        assertEquals(2, third.sparsePages)
        assertTrue(order(listOf(anchor), mode = mode).items.isEmpty())
    }

    @Test fun supplementalQueriesAreBoundedAndFavorOtherCategories() {
        val channels = listOf("电影", "科幻片", "剧集", "动漫", "未分类").map { CatalogChannel(it, it) }
        assertEquals(setOf("剧集", "动漫"), supplementalChannels(channels, 0, listOf(film("a"))).map { it.id }.toSet())
        assertTrue(supplementalChannels(emptyList(), 0, emptyList()).isEmpty())
    }

    @Test fun crossSourceHandoffKeepsBudgetAndDoesNotReturnToFailedSource() {
        val tracker = AutoSourceFailoverTracker(maxAttempts = 2)
        val ep = Episode(1, "第1集", "https://example.org/1")
        val routes = listOf(PlaybackRoute("line", "线路", listOf(ep)))
        tracker.attach("A", 1, "line")
        tracker.recordAttempt(1000L)
        tracker.expectSwitch("B", 1)
        tracker.attach("B", 1, "line")
        assertEquals(1, tracker.attemptCount)
        assertEquals(10_000L, tracker.remainingCooldown(3_000L))
        assertNull(tracker.selectFallbackMovie(ep, listOf(film("A"))) { routes })
        tracker.recordAttempt(14_000L)
        tracker.expectSwitch("C", 1)
        tracker.attach("C", 1, "line")
        assertFalse(tracker.canTrigger(40_000L))
        tracker.attach("C", 2, "line")
        assertTrue(tracker.canTrigger(40_000L))
    }
}
