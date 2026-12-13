package com.moying.app

import org.junit.Assert.*
import org.junit.Test

class FavoriteUpdatesTest {
    private val old = Movie("s:1", "A", "剧集", "2024", "", "", "", "", "", "", "", 12, 0)
    @Test fun onlyCountGenuineAdditions() {
        assertTrue(sameSeriesWithNewEpisodes(old, old.copy(episodeCount = 13)))
        assertFalse(sameSeriesWithNewEpisodes(old, old))
        assertFalse(sameSeriesWithNewEpisodes(old, old.copy(episodeCount = 9)))
        assertFalse(sameSeriesWithNewEpisodes(old, old.copy(year = "2025", episodeCount = 13)))
        assertFalse(sameSeriesWithNewEpisodes(old, old.copy(title = "B", episodeCount = 13)))
        assertFalse(sameSeriesWithNewEpisodes(old, old.copy(id = "s:2", episodeCount = 13)))
    }
}
