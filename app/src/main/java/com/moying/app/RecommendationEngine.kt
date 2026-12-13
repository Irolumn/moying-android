package com.moying.app

import java.text.SimpleDateFormat
import java.util.Locale
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.random.Random

private const val DayMillis = 86_400_000L

internal fun parseUpdateTime(raw: String): Long {
    val value = raw.trim()
    value.toLongOrNull()?.let {
        return when (value.length) {
            10 -> it * 1000L
            13 -> it
            else -> 0L
        }.coerceAtLeast(0L)
    }
    if (value.length < 10) return 0L
    val pattern = if (value.length >= 19) "yyyy-MM-dd HH:mm:ss" else "yyyy-MM-dd"
    return runCatching {
        SimpleDateFormat(pattern, Locale.ROOT).apply { isLenient = false }
            .parse(value.replace('T', ' '))?.time ?: 0L
    }.getOrDefault(0L)
}

/** 仅比较当前片源上报的日、周点击；缺失时不给热度分，不把采集顺序当点击量。 */
internal fun Movie.heatBonus(now: Long): Float {
    val daily = maxOf(dailyHits.toDouble(), weeklyHits / 7.0)
    val hits = (ln(1.0 + daily) * 4.0).coerceAtMost(40.0)
    val age = now - updatedAtMillis
    val update = if (updatedAtMillis > 0 && age in 0..(14 * DayMillis)) 10.0 * (1 - age / (14.0 * DayMillis)) else 0.0
    return (hits + update).toFloat()
}

internal data class ViewingProfile(
    val watched: List<Movie>,
    val favorites: List<Movie>,
    val weights: Map<String, Int>,
)

/** 只从仍在历史里的条目学习。老版本没有计时数据时才使用播放位置作弱信号。 */
internal fun viewingProfile(
    history: List<Pair<WatchHistory, Movie>>,
    days: List<DailyWatchBucket>,
    favorites: List<Movie>,
    feedback: RecommendationFeedbackSnapshot,
    now: Long,
): ViewingProfile {
    val weights = linkedMapOf<String, Int>()
    val titles = hashSetOf<Pair<String, String>>()
    val watched = history.mapNotNull { (record, film) ->
        if (feedback.isDismissed(film)) return@mapNotNull null
        val timed = days.mapNotNull { it.movies[film.id] }
        val seconds = if (timed.isEmpty()) record.positionMillis / 1000L else timed.sum()
        if (seconds < 30 || !titles.add(film.recommendationTitleKey())) return@mapNotNull null
        val duration = record.durationMillis / 1000L
        val fraction = if (duration > 0L) (seconds.toDouble() / duration).coerceIn(0.0, 1.0) else 0.0
        val completed = duration > 0 && isHistoryWatched(record) && fraction >= 0.75
        val following = film.episodeCount > 1 && record.episode > 1 && seconds >= 300
        val engagement = if (timed.isEmpty()) 2.0 else 1.0 + minOf(3.0, seconds / 600.0) +
            fraction * 2 + (if (completed) 2 else 0) + (if (following) 2 else 0)
        val ageDays = (now - record.watchedAt).coerceAtLeast(0) / DayMillis
        val weight = (engagement / (1 + ageDays / 14.0)).roundToInt()
        if (weight == 0) return@mapNotNull null
        weights[film.id] = weight
        film
    }
    return ViewingProfile(watched, favorites.filterNot(feedback::isDismissed)
        .distinctBy { it.recommendationTitleKey() }.take(48), weights)
}

internal data class FeedPick(val movie: Movie, val reason: String? = null)

private enum class Lane { TASTE, HOT, CLASSIC, DISCOVER, SURPRISE }

// 20 个位置交错分布，短页延续上页的比例。候选不足时从其他队列补齐。
private val slots = run {
    listOf(Lane.TASTE, Lane.HOT, Lane.TASTE, Lane.DISCOVER, Lane.CLASSIC, Lane.TASTE, Lane.HOT, Lane.TASTE, Lane.DISCOVER, Lane.TASTE,
        Lane.CLASSIC, Lane.HOT, Lane.TASTE, Lane.SURPRISE, Lane.TASTE, Lane.DISCOVER, Lane.HOT, Lane.TASTE, Lane.CLASSIC, Lane.TASTE)
}

internal fun personalPicks(
    movies: List<Movie>, profile: ViewingProfile, feedback: RecommendationFeedbackSnapshot,
    now: Long, year: Int, seed: Int, start: Int,
): List<FeedPick> {
    val eligible = movies.filterNot(feedback::isDismissed)
    val watched = profile.watched
    val favorites = profile.favorites
    val learned = watched + favorites
    val known = learned.mapTo(hashSetOf()) { it.recommendationTitleKey() }
    val watchedTopics = watched.flatMapTo(hashSetOf()) { metadataValues(it.genres) }
    val topics = watchedTopics + favorites.flatMap { metadataValues(it.genres) }
    val categories = learned.mapTo(hashSetOf()) { it.category }
    val (seen, pool) = eligible.partition { it.recommendationTitleKey() in known }
    val taste = rankHomePage(if (learned.isEmpty()) mixHomeRecommendations(pool) else pool,
        watched, favorites, feedback, profile.weights)
    val disliked = feedback.dislikedGenres.keys
    val neutral = pool.filter { film -> metadataValues(film.genres).none { it in disliked } }
    val explore = neutral.filter { film ->
        val genres = metadataValues(film.genres)
        if (genres.isEmpty()) film.category !in categories else genres.none { it in topics }
    }
    val hot = neutral.filter { it.heatBonus(now) > 0 || parseMovieYear(it.year) in year - 1..year }
        .sortedByDescending { it.heatBonus(now) + parseMovieScore(it.score) + if (isOngoingStatus(it.status)) 4f else 0f }
    val classic = neutral.filter { parseMovieScore(it.score) >= 7.5f && parseMovieYear(it.year) in 1900..year - 2 }
        .sortedByDescending { parseMovieScore(it.score) }
    val queues = mapOf(
        Lane.TASTE to taste.iterator(), Lane.HOT to hot.iterator(), Lane.CLASSIC to classic.iterator(),
        Lane.DISCOVER to mixHomeRecommendations(explore).iterator(), Lane.SURPRISE to neutral.shuffled(Random(seed)).iterator(),
    )
    val used = HashSet<String>()
    val result = ArrayList<FeedPick>(eligible.size)
    fun pick(lane: Lane): Boolean {
        val queue = queues.getValue(lane)
        while (queue.hasNext()) {
            val movie = queue.next()
            if (!used.add(movie.id)) continue
            val reason = when (lane) {
                Lane.HOT -> if (movie.dailyHits > 0 || movie.weeklyHits > 0) "片源热播" else "近期精选"
                Lane.CLASSIC -> "高分经典"
                Lane.DISCOVER -> "探索新题材"
                Lane.SURPRISE -> "随机发现"
                Lane.TASTE -> metadataValues(movie.genres).firstOrNull { it in topics }?.let {
                    if (it in watchedTopics) "看过同类 · $it" else "收藏同类 · $it"
                }
            }
            result += FeedPick(movie, reason)
            return true
        }
        return false
    }
    repeat(pool.size) {
        val lane = slots[(start + it) % slots.size]
        if (!pick(lane)) pick(Lane.TASTE)
    }
    seen.forEach { result += FeedPick(it) }
    return result
}
