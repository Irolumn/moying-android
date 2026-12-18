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

/** 识别采集站高频日更易霸榜的品类（综艺、短剧、解说/赛事等），用户未主动偏好时在推荐流中降权并限额。 */
internal fun Movie.isDailyChatterCategory(): Boolean {
    val cat = category.trim()
    val std = standardChannel(cat)
    if (std == "综艺" || std == "短剧") return true
    val combined = "$cat $genres"
    return combined.contains("综艺") || combined.contains("短剧") ||
        combined.contains("真人秀") || combined.contains("脱口秀") ||
        combined.contains("伦理") || combined.contains("福利") ||
        combined.contains("体育") || combined.contains("赛事")
}

/** 识别港台剧/港台综艺等高频日更区域细分（不误伤经典港台电影），用户未偏好时避免扎堆占屏。 */
internal fun Movie.isHkTwDramaOrVariety(): Boolean {
    val cat = category.trim()
    if (standardChannel(cat) == "电影") return false
    val reg = region.trim()
    val isHkTwCategory = cat.contains("港") || cat.contains("台") || cat.contains("澳")
    val isHkTwRegion = reg.contains("香港") || reg.contains("台湾") || reg.contains("港台") || reg.contains("澳门")
    return isHkTwCategory || isHkTwRegion
}

internal fun Movie.isSecondaryFloodCandidate(): Boolean =
    isDailyChatterCategory() || isHkTwDramaOrVariety()

internal fun Movie.diversityBucketKey(): String {
    val cat = category.trim()
    val std = standardChannel(cat)
    return when {
        cat.contains("短剧") || genres.contains("短剧") -> "short"
        isDailyChatterCategory() -> "variety"
        isHkTwDramaOrVariety() -> "hktw-series"
        std != null -> "ch:$std"
        cat.isNotBlank() && cat != "未分类" -> "raw:$cat"
        else -> "other"
    }
}

/**
 * 滑动窗口 + 头部限额多样性重排（参考 LibRerank-Community 策略）：
 * - 完整保留所有候选不丢片，仅在用户未主动偏好综艺/短剧/港台剧时，避免这些日更占榜品类挤占前 3 焦点位或连续刷屏；
 * - 若剩余候选全属受限分桶则自动松弛约束，保证列表不截断。
 */
internal fun <T> enforceRecommendationDiversity(
    items: List<T>,
    prefersVariety: Boolean,
    prefersHkTw: Boolean,
    movieOf: (T) -> Movie,
): List<T> {
    if (items.size <= 2 || (prefersVariety && prefersHkTw)) return items
    val remaining = ArrayList(items)
    val result = ArrayList<T>(items.size)
    var topVarietyCount = 0
    var topShortCount = 0
    var topHkTwCount = 0

    fun isRestricted(movie: Movie): Boolean =
        (!prefersVariety && movie.isDailyChatterCategory()) ||
            (!prefersHkTw && movie.isHkTwDramaOrVariety())

    fun canPlaceAt(index: Int, movie: Movie): Boolean {
        if (!isRestricted(movie)) return true
        // 前 3 焦点位（首行与聚光灯核心候选）优先留给主力影视（电影/剧集/动漫/纪录片）
        if (index < 3) return false
        val bucket = movie.diversityBucketKey()
        if (index < 15) {
            if (!prefersVariety && bucket == "variety" && topVarietyCount >= 1) return false
            if (!prefersVariety && bucket == "short" && topShortCount >= 1) return false
            if (!prefersHkTw && bucket == "hktw-series" && topHkTwCount >= 2) return false
        }
        val windowStart = (result.size - 5).coerceAtLeast(0)
        for (i in windowStart until result.size) {
            if (movieOf(result[i]).diversityBucketKey() == bucket) return false
        }
        return true
    }

    while (remaining.isNotEmpty()) {
        val pos = result.size
        val pickIndex = remaining.indexOfFirst { canPlaceAt(pos, movieOf(it)) }
        val chosen = remaining.removeAt(if (pickIndex >= 0) pickIndex else 0)
        val movie = movieOf(chosen)
        if (pos < 15) {
            when (movie.diversityBucketKey()) {
                "variety" -> topVarietyCount++
                "short" -> topShortCount++
                "hktw-series" -> topHkTwCount++
            }
        }
        result.add(chosen)
    }
    return result
}

internal fun personalPicks(
    movies: List<Movie>, profile: ViewingProfile, feedback: RecommendationFeedbackSnapshot,
    now: Long, year: Int, seed: Int, start: Int,
): List<FeedPick> {
    val eligible = movies.filterNot(feedback::isDismissed)
    val watched = profile.watched
    val favorites = profile.favorites
    val learned = watched + favorites
    val prefersVariety = learned.any { it.isDailyChatterCategory() }
    val prefersHkTw = learned.any { it.isHkTwDramaOrVariety() }
    fun Movie.unsolicitedFloodPenalty(): Float {
        var penalty = 0f
        if (!prefersVariety && isDailyChatterCategory()) penalty += 16f
        if (!prefersHkTw && isHkTwDramaOrVariety()) penalty += 10f
        return penalty
    }
    val known = learned.mapTo(hashSetOf()) { it.recommendationTitleKey() }
    val watchedTopics = watched.flatMapTo(hashSetOf()) { metadataValues(it.genres) }
    val topics = watchedTopics + favorites.flatMap { metadataValues(it.genres) }
    val categories = learned.mapTo(hashSetOf()) { it.category }
    val (seen, pool) = eligible.partition { it.recommendationTitleKey() in known }
    val taste = rankHomePage(
        movies = if (learned.isEmpty()) mixHomeRecommendations(pool) else pool,
        watched = watched,
        favorites = favorites,
        feedback = feedback,
        weights = profile.weights,
        demoteUnsolicitedFlood = true,
    )
    val disliked = feedback.dislikedGenres.keys
    val neutral = pool.filter { film -> metadataValues(film.genres).none { it in disliked } }
    val exploreRaw = neutral.filter { film ->
        val genres = metadataValues(film.genres)
        if (genres.isEmpty()) film.category !in categories else genres.none { it in topics }
    }
    // 「探索新题材」优先探索电影/剧集/动漫/纪录片等主力影视，避免用户没看过综艺/港台剧时反向猛推综艺和港台剧。
    val (exploreMainstream, exploreFlood) = exploreRaw.partition { it.unsolicitedFloodPenalty() == 0f }
    val exploreOrdered = mixHomeRecommendations(exploreMainstream) + mixHomeRecommendations(exploreFlood)
    val hot = neutral.filter { it.heatBonus(now) > 0 || parseMovieYear(it.year) in year - 1..year }
        .sortedByDescending {
            val ongoingBoost = if (isOngoingStatus(it.status) && !it.isSecondaryFloodCandidate()) 4f else 0f
            it.heatBonus(now) + parseMovieScore(it.score) + ongoingBoost - it.unsolicitedFloodPenalty()
        }
    val classic = neutral.filter { parseMovieScore(it.score) >= 7.5f && parseMovieYear(it.year) in 1900..year - 2 }
        .sortedByDescending { parseMovieScore(it.score) - it.unsolicitedFloodPenalty() * 0.25f }
    val (surpriseMainstream, surpriseFlood) = neutral.shuffled(Random(seed)).partition { it.unsolicitedFloodPenalty() == 0f }
    val queues = mapOf(
        Lane.TASTE to taste.iterator(),
        Lane.HOT to hot.iterator(),
        Lane.CLASSIC to classic.iterator(),
        Lane.DISCOVER to exploreOrdered.iterator(),
        Lane.SURPRISE to (surpriseMainstream + surpriseFlood).iterator(),
    )
    val used = HashSet<String>()
    val picked = ArrayList<FeedPick>(pool.size)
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
            picked += FeedPick(movie, reason)
            return true
        }
        return false
    }
    repeat(pool.size) {
        val lane = slots[(start + it) % slots.size]
        if (!pick(lane)) pick(Lane.TASTE)
    }
    val diversified = enforceRecommendationDiversity(
        items = picked,
        prefersVariety = prefersVariety,
        prefersHkTw = prefersHkTw,
        movieOf = { it.movie },
    )
    val result = ArrayList<FeedPick>(eligible.size)
    result.addAll(diversified)
    seen.forEach { result += FeedPick(it) }
    return result
}
