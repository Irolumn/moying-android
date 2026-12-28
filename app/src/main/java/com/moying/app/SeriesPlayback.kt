package com.moying.app

/** Public episode numbers are independent of the decoder's route-local offsets. */
internal data class SeriesLine(val season: Int, val byNumber: Map<Int, Episode>) {
    val latest = byNumber.keys.maxOrNull() ?: 0
    fun published(local: Int) = byNumber.entries.firstOrNull { it.value.number == local }?.key
}

internal fun PlaybackRoute.seriesLine(movie: Movie): SeriesLine? {
    var season: Int? = null
    val numbers = mutableMapOf<Int, Episode>()
    for ((key, offset) in transferIndex(movie)) {
        if (!key.startsWith("ep:")) continue
        val currentSeason = key.substringAfter(':').substringBefore(':').toIntOrNull() ?: continue
        if (season != null && season != currentSeason) return null
        val number = key.substringAfterLast(':').toIntOrNull()?.takeIf { it > 0 } ?: continue
        val episode = item(offset)?.takeIf { it.url.isNotBlank() } ?: continue
        season = currentSeason
        numbers[number] = episode
    }
    return SeriesLine(season ?: return null, numbers)
}

internal fun List<PlaybackRoute>.lineFor(record: WatchHistory?): PlaybackRoute? =
    if (record?.routeId == null) firstOrNull() else firstOrNull { it.id == record.routeId }

internal fun hasNewMainEpisode(
    old: Movie, previous: List<PlaybackRoute>, fresh: Movie, routes: List<PlaybackRoute>,
): Boolean {
    if (!sameSeriesIdentity(old, fresh)) return false
    val baseline = previous.mapNotNull { it.seriesLine(old) }.maxOfOrNull { it.latest } ?: return false
    return routes.any { route ->
        val before = previous.firstOrNull { it.id == route.id && it.name == route.name }?.seriesLine(old) ?: return@any false
        val now = route.seriesLine(fresh) ?: return@any false
        now.season == before.season && now.latest > baseline && before.latest in now.byNumber
    }
}

internal fun nextMainEpisode(movie: Movie, routes: List<PlaybackRoute>, record: WatchHistory): WatchHistory? {
    if (!isHistoryWatched(record)) return null
    val route = routes.lineFor(record) ?: return null
    val line = route.seriesLine(movie) ?: return null
    val next = (line.published(record.episode) ?: return null) + 1
    val episode = line.byNumber[next] ?: return null
    return WatchHistory(movie.id, episode.number, 0, 0, record.watchedAt, route.id, next)
}

internal fun MovieRepository.seriesResume(movie: Movie, record: WatchHistory?): WatchHistory? {
    if (record == null) return null
    val next = nextMainEpisode(movie, getPlaybackRoutes(movie.id), record) ?: return record
    val saved = (this as? TvBoxMovieRepository)?.episodeProgress(movie.id, next.routeId!!, next.episode)
    return if (saved != null && !saved.watched) next.copy(positionMillis = saved.position, durationMillis = saved.duration) else next
}

internal fun MovieRepository.tracking(movie: Movie, record: WatchHistory?, updated: Boolean): SeriesTrackingBadge? =
    computeSeriesTrackingBadge(movie, record, getPlaybackRoutes(movie.id), updated)
