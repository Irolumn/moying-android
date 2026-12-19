package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerEpisodeGuideTest {
    private val movie = Movie(
        id = "series", title = "长剧", category = "", year = "", region = "", genres = "",
        score = "", status = "", poster = "", backdrop = "", synopsis = "",
        episodeCount = 126, durationMillis = 0L,
    )
    private val episodes = (1..126).map { Episode(it, "第${it}集", "episode/$it") }

    private fun record(
        number: Int,
        status: OfflineStatus = OfflineStatus.COMPLETED,
        routeId: String = "main",
        movieId: String = movie.id,
    ) = OfflineRecord(
        cacheKey = ContentCacheKey.root(movieId, routeId, number),
        movie = movie.copy(id = movieId),
        routeId = routeId,
        routeName = routeId,
        routeEpisodeCount = episodes.size,
        episode = number,
        episodeName = "第${number}集",
        url = "episode/$number",
        status = status,
    )

    @Test
    fun cachedViewSpansRangesAndRespectsOrderAndRoute() {
        val records = listOf(
            record(122), record(2), record(56), record(127),
            record(3, routeId = "other"), record(4, movieId = "other"),
            record(2, OfflineStatus.PAUSED, routeId = "other"),
        )
        val index = indexEpisodeDownloads(records, movie.id, "main")
        assertEquals(listOf(2, 56, 122), completedEpisodes(episodes, index).map { it.number })
        assertEquals(listOf(122, 56, 2), completedEpisodes(episodes.asReversed(), index).map { it.number })
    }

    @Test
    fun snapshotChangesReplaceMembersEvenWhenTheCountStaysTheSame() {
        val first = listOf(record(2), record(3, OfflineStatus.DOWNLOADING))
        val second = listOf(record(2, OfflineStatus.FAILED), record(3))
        fun shown(records: List<OfflineRecord>) =
            completedEpisodes(episodes, indexEpisodeDownloads(records, movie.id, "main")).map { it.number }
        assertEquals(listOf(2), shown(first))
        assertEquals(listOf(3), shown(second))
        assertTrue(shown(OfflineStatus.entries.filter { it != OfflineStatus.COMPLETED }
            .mapIndexed { index, status -> record(index + 1, status) }).isEmpty())
        assertTrue(shown(emptyList()).isEmpty())
    }

    @Test
    fun sparseNumbersResolveToTheirActualRangeAndRow() {
        val sparse = episodes.filterNot { it.number in 2..11 }
        val regular = sparse.chunked(EpisodeRangeSize)
        val reversed = sparse.asReversed().chunked(EpisodeRangeSize)
        assertEquals(0, currentEpisodeRange(regular, 60))
        assertEquals(1, currentEpisodeRange(regular, 61))
        assertEquals(2, currentEpisodeRange(reversed, 1))
        assertEquals(48, episodeGridAnchor(regular[0], 60, columns = 4))
        assertEquals(0, episodeGridAnchor(regular[1], 60, columns = 4))
        assertEquals(0, episodeGridAnchor(emptyList(), 60, columns = 4))
        assertEquals(0, currentEpisodeRange(emptyList(), 60))
    }

    @Test
    fun clockPreservesBothLabelsUntilWidthAndHeightAreBothConstrained() {
        assertEquals(ClockLayout.INLINE, resolveClockLayout(142, 40, 142, 32))
        assertEquals(ClockLayout.STACKED, resolveClockLayout(110, 40, 142, 40))
        assertEquals(ClockLayout.SINGLE, resolveClockLayout(110, 40, 180, 48))
    }
}
