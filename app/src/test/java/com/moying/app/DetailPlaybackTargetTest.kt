package com.moying.app

import org.junit.Assert.*
import org.junit.Test

class DetailPlaybackTargetTest {
    private val a = PlaybackRoute("a", "主线", listOf(Episode(2, "第2集", "a2"), Episode(3, "第3集", "a3")))
    private val b = PlaybackRoute("b", "备线", listOf(Episode(3, "预告", "teaser"), Episode(9, "第3集", "b3")))
    private val resume = WatchHistory("film", 3, 14000, 82000, 123, "a")

    @Test fun resumeIsOnlyUsedOnTheRecordedRoute() {
        val same = detailPlaybackTarget(listOf(a, b), "a", resume)!!
        assertSame(resume, same.resume)
        assertEquals("a3", same.episode.url)
        val other = detailPlaybackTarget(listOf(a, b), "b", resume)!!
        assertEquals("b3", other.episode.url)
        assertNull(other.resume)
        assertEquals("b", other.route.id)
    }

    @Test fun missingRouteAndEmptyEpisodesAreNotPlayable() {
        assertNull(detailPlaybackTarget(listOf(a), "b", resume))
        assertNull(detailPlaybackTarget(listOf(a.copy(episodes = emptyList())), "a", resume))
        val target = detailPlaybackTarget(listOf(a), "a", resume.copy(episode = 99))!!
        assertNull(target.resume)
        assertEquals(2, target.episode.number)
    }
}
