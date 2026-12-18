package com.moying.app

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Calendar

internal const val RECOMMENDATION_FEEDBACK_STORE = "moying-recommend-feedback"

/** 本地推荐分栏。 */
internal enum class RecommendationMode(val label: String, val subtitle: String) {
    FOR_YOU("猜你喜欢", "结合观影偏好与多题材混排推荐"),
    TRENDING("近期热门", "结合片源热度、更新与口碑排序"),
    HIDDEN_GEMS("冷门佳片", "挖掘高口碑、经典年份与小众题材佳作"),
    SIMILAR("同类推荐", "按题材、地区与主创寻找风格相近影片"),
}

@Immutable
internal data class RecommendationFeedbackSnapshot(
    val dismissedMovieIds: Set<String> = emptySet(),
    val dismissedTitleKeys: Set<String> = emptySet(),
    val dislikedGenres: Map<String, Int> = emptyMap(),
    val genreUpdatedAt: Map<String, Long> = emptyMap(),
) {
    val dismissedCount: Int get() = dismissedMovieIds.size

    fun isDismissed(movie: Movie): Boolean =
        movie.id in dismissedMovieIds ||
            (dismissedTitleKeys.isNotEmpty() && movie.recommendationTitleKey().encodeKey() in dismissedTitleKeys)

    // 单片屏蔽保留到撤销或清空，题材影响每两周衰减一级。旧版数据从升级时起算。
    fun aged(now: Long): RecommendationFeedbackSnapshot {
        val remaining = dislikedGenres.mapValues { (genre, count) ->
            val elapsed = (now - (genreUpdatedAt[genre] ?: now)).coerceAtLeast(0L)
            count - (elapsed / (14L * 86_400_000L)).toInt()
        }.filterValues { it > 0 }
        return copy(dislikedGenres = remaining)
    }
}

private fun Pair<String, String>.encodeKey(): String = "$first|$second"

internal object RecommendationFeedbackCodec {
    fun encode(snapshot: RecommendationFeedbackSnapshot): String {
        val root = JSONObject()
        root.put("ids", JSONArray().apply { snapshot.dismissedMovieIds.forEach(::put) })
        root.put("titles", JSONArray().apply { snapshot.dismissedTitleKeys.forEach(::put) })
        root.put("genres", JSONObject().apply { snapshot.dislikedGenres.forEach { (k, v) -> put(k, v) } })
        root.put("at", JSONObject().apply { snapshot.genreUpdatedAt.forEach { (k, v) -> put(k, v) } })
        return root.toString()
    }

    fun decode(raw: String?): RecommendationFeedbackSnapshot {
        if (raw.isNullOrBlank()) return RecommendationFeedbackSnapshot()
        return runCatching {
            val root = JSONObject(raw)
            val ids = LinkedHashSet<String>()
            root.optJSONArray("ids")?.let { arr ->
                for (i in 0 until arr.length()) arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let(ids::add)
            }
            val titles = LinkedHashSet<String>()
            root.optJSONArray("titles")?.let { arr ->
                // Migrate stored title/year keys too so a different source cannot undo a dismissal.
                for (i in 0 until arr.length()) {
                    val key = arr.optString(i)
                    if ('|' in key) titles.add(recommendationIdentity(key.substringBeforeLast('|'), key.substringAfterLast('|')).encodeKey())
                }
            }
            val genres = LinkedHashMap<String, Int>()
            root.optJSONObject("genres")?.let { obj ->
                val it = obj.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val v = obj.optInt(k, 0)
                    if (v > 0) genres[k] = v
                }
            }
            val times = root.optJSONObject("at")
            val now = System.currentTimeMillis()
            RecommendationFeedbackSnapshot(ids, titles, genres, genres.keys.associateWith { times?.optLong(it, now) ?: now })
        }.getOrDefault(RecommendationFeedbackSnapshot())
    }
}

@Stable
internal class RecommendationFeedbackStore private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(RECOMMENDATION_FEEDBACK_STORE, Context.MODE_PRIVATE)
    var snapshot by mutableStateOf(readSnapshot())
        private set

    var multiSource by mutableStateOf(prefs.getBoolean(KeyMultiSource, false))
        private set

    fun toggleMultiSource() {
        multiSource = !multiSource
        prefs.edit().putBoolean(KeyMultiSource, multiSource).apply()
    }

    private fun readSnapshot(): RecommendationFeedbackSnapshot {
        val raw = prefs.getString(KeyPayload, null)
        val value = RecommendationFeedbackCodec.decode(raw)
        if (value.dislikedGenres.isNotEmpty() && raw != null && !raw.contains("\"at\":")) {
            prefs.edit().putString(KeyPayload, RecommendationFeedbackCodec.encode(value)).apply()
        }
        return value
    }

    @Synchronized
    fun reloadFromPreferences() {
        snapshot = readSnapshot()
        multiSource = prefs.getBoolean(KeyMultiSource, false)
    }

    private fun commit(next: RecommendationFeedbackSnapshot) {
        snapshot = next
        prefs.edit().putString(KeyPayload, RecommendationFeedbackCodec.encode(next)).apply()
    }

    @Synchronized
    fun markNotInterested(movie: Movie): (() -> Unit)? {
        if (snapshot.isDismissed(movie)) return null
        val previous = snapshot
        val now = System.currentTimeMillis()
        val nextIds = LinkedHashSet(snapshot.dismissedMovieIds).apply { add(movie.id) }
        val nextTitles = LinkedHashSet(snapshot.dismissedTitleKeys).apply {
            add(movie.recommendationTitleKey().encodeKey())
        }
        val nextGenres = LinkedHashMap(snapshot.dislikedGenres)
        val times = LinkedHashMap(snapshot.genreUpdatedAt)
        val active = snapshot.aged(now).dislikedGenres
        nextGenres.keys.retainAll(active.keys)
        times.keys.retainAll(active.keys)
        metadataValues(movie.genres).distinct().take(3).forEach { g ->
            nextGenres[g] = ((active[g] ?: 0) + 1).coerceAtMost(8)
            times[g] = now
        }
        // 控制上限，防止长期使用后存储膨胀。
        while (nextIds.size > 300) nextIds.remove(nextIds.first())
        while (nextTitles.size > 300) nextTitles.remove(nextTitles.first())
        val next = RecommendationFeedbackSnapshot(nextIds, nextTitles, nextGenres, times)
        commit(next)
        return {
            synchronized(this) {
                if (snapshot === next) commit(previous)
            }
        }
    }

    @Synchronized
    fun clearAll() {
        commit(RecommendationFeedbackSnapshot())
    }

    companion object {
        private const val KeyPayload = "payload"
        private const val KeyMultiSource = "multi-source"
        @Volatile private var instance: RecommendationFeedbackStore? = null

        fun get(context: Context): RecommendationFeedbackStore = instance ?: synchronized(this) {
            instance ?: RecommendationFeedbackStore(context.applicationContext).also { instance = it }
        }
    }
}

private val scoreNumberRegex = Regex("""\d+(?:\.\d+)?""")
private val yearNumberRegex = Regex("""(?:19|20)\d{2}""")

internal fun parseMovieScore(raw: String): Float =
    scoreNumberRegex.find(raw)?.value?.toFloatOrNull()?.takeIf { it in 0.1f..10f } ?: 0f

internal fun parseMovieYear(raw: String): Int =
    yearNumberRegex.find(raw)?.value?.toIntOrNull() ?: 0

/** 只处理新到的一页，已展示的海报不重新排位。评分相同则保留片源顺序。 */
internal fun rankHomePage(
    movies: List<Movie>,
    watched: List<Movie>,
    favorites: List<Movie>,
    feedback: RecommendationFeedbackSnapshot = RecommendationFeedbackSnapshot(),
    weights: Map<String, Int> = emptyMap(),
    demoteUnsolicitedFlood: Boolean = false,
): List<Movie> {
    val filtered = if (feedback.dismissedMovieIds.isEmpty() && feedback.dismissedTitleKeys.isEmpty()) {
        movies
    } else {
        movies.filterNot { feedback.isDismissed(it) }
    }
    if (filtered.size < 2) return filtered
    val learned = watched + favorites
    val prefersVariety = learned.any { it.isDailyChatterCategory() }
    val prefersHkTw = learned.any { it.isHkTwDramaOrVariety() }
    fun floodOffset(movie: Movie): Int {
        if (!demoteUnsolicitedFlood) return 0
        var offset = 0
        if (!prefersVariety && movie.isDailyChatterCategory()) offset -= 6
        if (!prefersHkTw && movie.isHkTwDramaOrVariety()) offset -= 4
        return offset
    }
    if (watched.isEmpty() && favorites.isEmpty() && feedback.dislikedGenres.isEmpty()) {
        return if (!demoteUnsolicitedFlood) filtered
        else filtered.sortedByDescending { floodOffset(it) }
    }
    val genres = mutableMapOf<String, Int>()
    val categories = mutableMapOf<String, Int>()
    val known = hashSetOf<Pair<String, String>>()
    fun learn(movie: Movie, weight: Int) {
        known.add(movie.recommendationTitleKey())
        val category = movie.category.trim()
        if (category.isNotEmpty() && category != "未分类") {
            categories[category] = (categories[category] ?: 0) + weight
        }
        for (genre in metadataValues(movie.genres).distinct()) {
            genres[genre] = (genres[genre] ?: 0) + weight
        }
    }
    watched.forEachIndexed { index, movie -> learn(movie, weights[movie.id] ?: if (index < 6) 2 else 1) }
    favorites.forEach { learn(it, 5) }
    // 只取最匹配的题材，避免堆砌标签的片名占优；并施加轻度「不感兴趣」与非偏好日更霸榜品类降权。
    return filtered.map { movie ->
        val movieGenres = metadataValues(movie.genres)
        val penalty = movieGenres.maxOfOrNull { feedback.dislikedGenres[it] ?: 0 } ?: 0
        val score = if (movie.recommendationTitleKey() in known) -1 - penalty else {
            val bestGenre = movieGenres.maxOfOrNull { genres[it] ?: 0 } ?: 0
            bestGenre * 2 + (categories[movie.category.trim()] ?: 0) - penalty * 2 + floodOffset(movie)
        }
        movie to score
    }.sortedByDescending { it.second }.map { it.first }
}

private val nicheAcclaimedGenres = setOf(
    "纪录片", "纪录", "悬疑", "科幻", "文艺", "传记", "历史", "战争", "犯罪",
    "奇幻", "惊悚", "音乐", "剧情", "剧情片", "动画", "动画电影", "武侠", "灾难", "冒险",
)

internal fun isOngoingStatus(status: String): Boolean =
    !status.contains("完结") && (status.contains("更新") || status.contains("连载") || status.contains("热播"))

private fun isCompletedStatus(movie: Movie): Boolean {
    if (isOngoingStatus(movie.status)) return false
    val s = movie.status
    return movie.episodeCount <= 1 ||
        s.contains("完结") || s.contains("全") || s.contains("正片") ||
        s.contains("HD", ignoreCase = true) || s.contains("BD", ignoreCase = true) ||
        s.contains("TC", ignoreCase = true)
}

private fun trendingScore(
    movie: Movie,
    index: Int,
    total: Int,
    categoryCounts: Map<String, Int>,
    genreCounts: Map<String, Int>,
    currentYear: Int,
    now: Long,
): Float {
    val year = parseMovieYear(movie.year)
    val score = parseMovieScore(movie.score)
    val recencyBonus = when {
        year == currentYear -> 15f
        year == currentYear - 1 -> 10f
        year == currentYear - 2 -> 5f
        else -> 0f
    }
    val isChatter = movie.isDailyChatterCategory()
    val isHkTw = movie.isHkTwDramaOrVariety()
    val hotStatusBonus = when {
        isOngoingStatus(movie.status) && !isChatter -> 9f
        else -> 0f
    }
    val episodeBuzz = if (movie.episodeCount >= 6 && !isChatter) 5f else 0f
    val catFreq = (categoryCounts[movie.category.trim()] ?: 1).toFloat() / total.coerceAtLeast(1)
    val genreFreq = metadataValues(movie.genres).maxOfOrNull { (genreCounts[it] ?: 1).toFloat() / total.coerceAtLeast(1) } ?: catFreq
    val mainstreamBonus = if (isChatter || isHkTw) 0f else (catFreq * 0.5f + genreFreq * 0.5f) * 6f
    val freshnessBonus = ((total - index).toFloat() / total.coerceAtLeast(1)) * 4f
    val breakoutHit = movie.dailyHits >= 500 || movie.weeklyHits >= 3_000 || score >= 8.2f
    val floodDemotion = when {
        breakoutHit -> 0f
        isChatter -> -14f
        isHkTw -> -9f
        else -> 0f
    }
    return movie.heatBonus(now) + recencyBonus + hotStatusBonus + episodeBuzz + mainstreamBonus + freshnessBonus + score * 2f + floodDemotion
}

/**
 * 在本次新增的候选中排序，已有的展示顺序由首页保留。
 * - FOR_YOU（猜你喜欢）：保留个性化偏好排序并过滤「不感兴趣」；冷启动时多分类混排；
 * - TRENDING（近期热门）：近两年新片 + 热播连载状态 + 片单前排时效优先；
 * - HIDDEN_GEMS（冷门佳片）：反热榜策略——挖掘高口碑、经典老片、完结电影、小众低频题材与深页遗珠，
 *   避免在采集站 vod_score 普遍为 0.0 / 年份集中于当年时退化为与「近期热门」完全相同的排序；
 * - SIMILAR（同类推荐）：围绕锚点影片（最近观看、收藏或当前代表影片）做题材/分类/地区/主创匹配。
 */
internal fun curateRecommendations(
    movies: List<Movie>,
    mode: RecommendationMode,
    watched: List<Movie>,
    favorites: List<Movie>,
    feedback: RecommendationFeedbackSnapshot,
    similarAnchor: Movie? = null,
    currentYear: Int = Calendar.getInstance().get(Calendar.YEAR),
    now: Long = System.currentTimeMillis(),
): List<Movie> {
    val visible = movies.filterNot { feedback.isDismissed(it) }
    if (visible.isEmpty()) return emptyList()
    val categoryCounts = HashMap<String, Int>()
    val genreCounts = HashMap<String, Int>()
    for (movie in visible) {
        val cat = movie.category.trim()
        if (cat.isNotEmpty()) categoryCounts[cat] = (categoryCounts[cat] ?: 0) + 1
        for (g in metadataValues(movie.genres).distinct()) {
            genreCounts[g] = (genreCounts[g] ?: 0) + 1
        }
    }
    return when (mode) {
        RecommendationMode.FOR_YOU -> personalPicks(visible, ViewingProfile(watched, favorites, emptyMap()),
            feedback, now, currentYear, seed = 0, start = 0).map { it.movie }
        RecommendationMode.TRENDING -> {
            val total = visible.size
            val learned = watched + favorites
            val scored = visible.mapIndexed { index, movie ->
                movie to trendingScore(movie, index, total, categoryCounts, genreCounts, currentYear, now)
            }.sortedByDescending { it.second }.map { it.first }
            enforceRecommendationDiversity(
                items = scored,
                prefersVariety = learned.any { it.isDailyChatterCategory() },
                prefersHkTw = learned.any { it.isHkTwDramaOrVariety() },
                movieOf = { it },
            )
        }
        RecommendationMode.HIDDEN_GEMS -> {
            val total = visible.size
            val knownKeys = (watched + favorites).mapTo(hashSetOf()) { it.recommendationTitleKey() }
            // 先定位「近期热门」前列，在片单充足时对热榜头部施加反热榜降权，保证冷门佳片真正发掘差异片单。
            val trendingTopIds = if (total >= 6) {
                val cutoff = minOf(8, (total * 2) / 5).coerceAtLeast(3)
                visible.mapIndexed { idx, m ->
                    m.id to trendingScore(m, idx, total, categoryCounts, genreCounts, currentYear, now)
                }.sortedByDescending { it.second }.take(cutoff).mapTo(hashSetOf()) { it.first }
            } else emptySet()

            visible.mapIndexed { index, movie ->
                val score = parseMovieScore(movie.score)
                val year = parseMovieYear(movie.year)
                val ongoing = isOngoingStatus(movie.status)
                val cat = movie.category.trim()
                val movieGenres = metadataValues(movie.genres)

                val highScoreBonus = when {
                    score >= 8.5f -> 64f + (score - 8.5f) * 12f
                    score >= 7.8f -> 48f + (score - 7.8f) * 18f
                    score >= 7.0f -> 28f + (score - 7.0f) * 18f
                    score >= 6.5f -> 12f
                    else -> 0f
                }
                val classicBonus = when {
                    year in 1950..(currentYear - 4) -> 34f
                    year in (currentYear - 3)..(currentYear - 2) -> 24f
                    year == currentYear - 1 -> 8f
                    year >= currentYear && ongoing -> -18f
                    else -> 0f
                }
                val catFreq = (categoryCounts[cat] ?: 1).toFloat() / total.coerceAtLeast(1)
                val rarestGenreFreq = movieGenres.minOfOrNull { (genreCounts[it] ?: 1).toFloat() / total.coerceAtLeast(1) } ?: catFreq
                val scarcity = (1f - (catFreq * 0.5f + rarestGenreFreq * 0.5f)).coerceIn(0f, 1f)
                val acclaimedNiche = if (movieGenres.any { it in nicheAcclaimedGenres } || cat in nicheAcclaimedGenres) 10f else 0f
                val nicheBonus = scarcity * 24f + acclaimedNiche

                val completedBonus = if (isCompletedStatus(movie)) 14f else 0f
                val metadataRichness = (if (movie.director.isNotBlank()) 3f else 0f) +
                    (if (movie.cast.isNotBlank()) 2f else 0f) +
                    (if (movie.synopsis.length >= 24) 3f else 0f)
                val deepCatalogBonus = (index.toFloat() / total.coerceAtLeast(1)) * 16f
                val isTrueClassicMasterpiece = score >= 8.2f && year in 1950..(currentYear - 2)
                val antiTrendingPenalty = if (movie.id in trendingTopIds && !isTrueClassicMasterpiece) -38f else 0f
                val unseenBonus = if (movie.recommendationTitleKey() !in knownKeys) 10f else -22f
                val dislikePenalty = -(movieGenres.maxOfOrNull { feedback.dislikedGenres[it] ?: 0 } ?: 0) * 6f
                val deterministicTie = ((movie.id.hashCode() and 0xFF) / 255f) * 1.5f

                movie to (
                    highScoreBonus + classicBonus + nicheBonus + completedBonus +
                        metadataRichness + deepCatalogBonus + antiTrendingPenalty +
                        unseenBonus + dislikePenalty + deterministicTie
                    )
            }.sortedByDescending { it.second }.map { it.first }
        }
        RecommendationMode.SIMILAR -> {
            val anchor = similarAnchor ?: watched.firstOrNull() ?: favorites.firstOrNull()
                ?: visible.maxByOrNull { parseMovieScore(it.score) } ?: visible.first()
            val anchorKey = anchor.recommendationTitleKey()
            val anchorGenres = metadataValues(anchor.genres).toSet()
            val anchorRegions = metadataValues(anchor.region).toSet()
            val anchorCredits = (metadataValues(anchor.director) + metadataValues(anchor.cast)).toSet()
            visible
                .filter { it.id != anchor.id && it.recommendationTitleKey() != anchorKey }
                .mapNotNull { other ->
                    val commonGenres = metadataValues(other.genres).distinct().count {
                        it in anchorGenres && it !in setOf("电影", "剧集", "电视剧", "未分类")
                    }
                    val sameCategory = if (anchor.category.isNotBlank() && other.category == anchor.category) 3 else 0
                    val commonRegion = metadataValues(other.region).count { it in anchorRegions }
                    val commonCredits = (metadataValues(other.director) + metadataValues(other.cast)).distinct().count { it in anchorCredits }
                    val specificCategory = sameCategory > 0 && standardChannel(other.category) == null && other.category != "未分类"
                    if (commonGenres == 0 && commonCredits == 0 && !specificCategory) return@mapNotNull null
                    val qualityBoost = if (parseMovieScore(other.score) >= 7.5f) 1 else 0
                    val penalty = metadataValues(other.genres).maxOfOrNull { feedback.dislikedGenres[it] ?: 0 } ?: 0
                    other to (commonGenres * 5 + commonCredits * 6 + sameCategory + commonRegion * 2 + qualityBoost - penalty * 2)
                }
                .sortedByDescending { it.second }
                .map { it.first }
        }
    }
}

/** 轮流展示各分类，同一分类内保留片源顺序。 */
internal fun mixHomeRecommendations(movies: List<Movie>, previousTop: List<String> = emptyList()): List<Movie> {
    if (movies.size < 2) return movies
    if (previousTop.isNotEmpty()) {
        val (fresh, repeated) = movies.partition { it.id !in previousTop }
        // 小片单也要能换首屏，保留所有候选，不影响分类和搜索排序。
        if (fresh.isEmpty()) {
            val mixed = mixHomeRecommendations(movies)
            val start = mixed.indexOfFirst { it.id == previousTop.first() } + 1
            return mixed.drop(start) + mixed.take(start)
        }
        return mixHomeRecommendations(fresh) + mixHomeRecommendations(repeated)
    }

    val categories = movies.groupBy { it.category.trim().ifBlank { "未分类" } }
    val broadGroups = movies.groupBy { movie ->
        val category = movie.category.trim().ifBlank { "未分类" }
        standardChannel(category) ?: category
    }
    val groups = when {
        broadGroups.size > 1 -> broadGroups
        categories.size > 1 -> categories
        else -> movies.groupBy { metadataValues(it.genres).firstOrNull().orEmpty() }
    }
    if (groups.size == 1) return movies

    val remaining = ArrayDeque(groups.values.map { it.iterator() })
    return buildList(movies.size) {
        while (remaining.isNotEmpty()) {
            val group = remaining.removeFirst()
            add(group.next())
            if (group.hasNext()) remaining.addLast(group)
        }
    }
}

private val recommendationWhitespace = Regex("\\s+")

internal fun Movie.catalogTitleKey(): Pair<String, String> {
    val normalizedTitle = Normalizer.normalize(title, Normalizer.Form.NFKC)
        .trim().lowercase().replace(recommendationWhitespace, " ")
    val normalizedYear = Normalizer.normalize(year, Normalizer.Form.NFKC).trim()
    return normalizedTitle to normalizedYear
}
