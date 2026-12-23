package com.moying.app

data class Movie(
    val id: String,
    val title: String,
    val category: String,
    val year: String,
    val region: String,
    val genres: String,
    val score: String,
    val status: String,
    val poster: String,
    val backdrop: String,
    val synopsis: String,
    val episodeCount: Int,
    val durationMillis: Long,
    val sourceCredit: String = "",
    val director: String = "",
    val cast: String = "",
    val weeklyHits: Long = 0,
    val dailyHits: Long = 0,
    val updatedAtMillis: Long = 0,
)

data class WatchHistory(
    val movieId: String,
    val episode: Int,
    val positionMillis: Long,
    val durationMillis: Long,
    val watchedAt: Long,
    val routeId: String? = null,
    // Optional published number for display only. Decoders and cache keys use the route-local episode.
    val publishedEpisode: Int? = null,
) {
    val displayEpisode: Int get() = publishedEpisode ?: episode
}

data class MoviePage(val items: List<Movie>, val hasMore: Boolean)

/** 行为/领域常量，不包含任何视觉参数。 */
object Playback {
    const val FirstEpisode = 1
    const val Start = 0L
    const val MillisPerSecond = 1_000L
    const val SecondsPerMinute = 60L
    const val DefaultSpeed = 1f
    const val HoldSpeed = 3f
    val HoldSpeedOptions = listOf(2f, 3f, 4f)
    const val DoubleTapSeekMillis = 10_000L
    val Speeds = listOf(.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f)
    val AllowedSpeeds = (Speeds + HoldSpeedOptions).distinct()
}

object Catalog {
    const val PageSize = 6
    const val FirstPage = 0
    const val ImageCacheKiB = 16 * 1024
    const val BitmapBytesPerPixel = 4
    const val BytesPerKiB = 1024
}
