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

/** 智能推荐 2.0 分栏模式：猜你喜欢、近期热门、冷门佳片、同类推荐。 */
internal enum class RecommendationMode(val label: String) {
    FOR_YOU("猜你喜欢"),
    TRENDING("近期热门"),
    HIDDEN_GEMS("冷门佳片"),
    SIMILAR("同类推荐"),
}

@Immutable
internal data class RecommendationFeedbackSnapshot(
    val dismissedMovieIds: Set<String> = emptySet(),
    val dismissedTitleKeys: Set<String> = emptySet(),
    val dislikedGenres: Map<String, Int> = emptyMap(),
) {
    val dismissedCount: Int get() = dismissedMovieIds.size

    fun isDismissed(movie: Movie): Boolean =
        movie.id in dismissedMovieIds || movie.recommendationTitleKey().encodeKey() in dismissedTitleKeys
}

private fun Pair<String, String>.encodeKey(): String = "$first|$second"

internal object RecommendationFeedbackCodec {
    fun encode(snapshot: RecommendationFeedbackSnapshot): String {
        val root = JSONObject()
        root.put("ids", JSONArray().apply { snapshot.dismissedMovieIds.forEach(::put) })
        root.put("titles", JSONArray().apply { snapshot.dismissedTitleKeys.forEach(::put) })
        root.put("genres", JSONObject().apply { snapshot.dislikedGenres.forEach { (k, v) -> put(k, v) } })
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
                for (i in 0 until arr.length()) arr.optString(i).trim().takeIf { it.isNotEmpty() }?.let(titles::add)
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
            RecommendationFeedbackSnapshot(ids, titles, genres)
        }.getOrDefault(RecommendationFeedbackSnapshot())
    }
}

@Stable
internal class RecommendationFeedbackStore private constructor(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(RECOMMENDATION_FEEDBACK_STORE, Context.MODE_PRIVATE)
    var snapshot by mutableStateOf(RecommendationFeedbackCodec.decode(prefs.getString(KeyPayload, null)))
        private set

    @Synchronized
    fun reloadFromPreferences() {
        snapshot = RecommendationFeedbackCodec.decode(prefs.getString(KeyPayload, null))
    }

    private fun commit(next: RecommendationFeedbackSnapshot) {
        snapshot = next
        prefs.edit().putString(KeyPayload, RecommendationFeedbackCodec.encode(next)).apply()
    }

    @Synchronized
    fun markNotInterested(movie: Movie) {
        val nextIds = LinkedHashSet(snapshot.dismissedMovieIds).apply { add(movie.id) }
        val nextTitles = LinkedHashSet(snapshot.dismissedTitleKeys).apply {
            add(movie.recommendationTitleKey().encodeKey())
        }
        val nextGenres = LinkedHashMap(snapshot.dislikedGenres)
        metadataValues(movie.genres).distinct().take(3).forEach { g ->
            nextGenres[g] = ((nextGenres[g] ?: 0) + 1).coerceAtMost(8)
        }
        // 控制上限，防止长期使用后存储膨胀。
        while (nextIds.size > 300) nextIds.remove(nextIds.first())
        while (nextTitles.size > 300) nextTitles.remove(nextTitles.first())
        commit(RecommendationFeedbackSnapshot(nextIds, nextTitles, nextGenres))
    }

    @Synchronized
    fun undoNotInterested(movie: Movie) {
        val nextIds = LinkedHashSet(snapshot.dismissedMovieIds).apply { remove(movie.id) }
        val nextTitles = LinkedHashSet(snapshot.dismissedTitleKeys).apply {
            remove(movie.recommendationTitleKey().encodeKey())
        }
        val nextGenres = LinkedHashMap(snapshot.dislikedGenres)
        metadataValues(movie.genres).distinct().take(3).forEach { g ->
            val left = (nextGenres[g] ?: 0) - 1
            if (left <= 0) nextGenres.remove(g) else nextGenres[g] = left
        }
        commit(RecommendationFeedbackSnapshot(nextIds, nextTitles, nextGenres))
    }

    @Synchronized
    fun clearAll() {
        commit(RecommendationFeedbackSnapshot())
    }

    companion object {
        private const val KeyPayload = "payload"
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
): List<Movie> {
    val filtered = if (feedback.dismissedMovieIds.isEmpty() && feedback.dismissedTitleKeys.isEmpty()) {
        movies
    } else {
        movies.filterNot { feedback.isDismissed(it) }
    }
    if (filtered.size < 2 || (watched.isEmpty() && favorites.isEmpty() && feedback.dislikedGenres.isEmpty())) return filtered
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
    watched.forEachIndexed { index, movie -> learn(movie, if (index < 6) 2 else 1) }
    favorites.forEach { learn(it, 3) }
    // 只取最匹配的题材，避免堆砌标签的片名占优；并施加轻度「不感兴趣」题材降权。
    return filtered.map { movie ->
        val movieGenres = metadataValues(movie.genres)
        val penalty = movieGenres.maxOfOrNull { feedback.dislikedGenres[it] ?: 0 } ?: 0
        val score = if (movie.recommendationTitleKey() in known) -1 - penalty else {
            val bestGenre = movieGenres.maxOfOrNull { genres[it] ?: 0 } ?: 0
            bestGenre * 2 + (categories[movie.category.trim()] ?: 0) - penalty * 2
        }
        movie to score
    }.sortedByDescending { it.second }.map { it.first }
}

/**
 * 智能推荐 2.0 本地实时分栏排位器：
 * - FOR_YOU（猜你喜欢）：保留个性化偏好排序并过滤「不感兴趣」；
 * - TRENDING（近期热门）：近两年新片 + 热门连载状态 + 高关注度优先；
 * - HIDDEN_GEMS（冷门佳片）：挖掘高分佳作（>= 7.5 或高口碑非最新热榜经典）；
 * - SIMILAR（同类推荐）：围绕锚点影片（最近观看或收藏）做题材/分类/地区/主创匹配。
 */
internal fun curateRecommendations(
    movies: List<Movie>,
    mode: RecommendationMode,
    watched: List<Movie>,
    favorites: List<Movie>,
    feedback: RecommendationFeedbackSnapshot,
    similarAnchor: Movie? = null,
    currentYear: Int = Calendar.getInstance().get(Calendar.YEAR),
): List<Movie> {
    val visible = movies.filterNot { feedback.isDismissed(it) }
    if (visible.size < 2) return visible
    return when (mode) {
        RecommendationMode.FOR_YOU -> rankHomePage(visible, watched, favorites, feedback)
        RecommendationMode.TRENDING -> {
            visible.mapIndexed { index, movie ->
                val year = parseMovieYear(movie.year)
                val score = parseMovieScore(movie.score)
                val recencyBonus = when {
                    year >= currentYear -> 40f
                    year == currentYear - 1 -> 28f
                    year == currentYear - 2 -> 14f
                    else -> 0f
                }
                val hotStatusBonus = when {
                    movie.status.contains("更新") || movie.status.contains("连载") -> 14f
                    movie.status.contains("HD", ignoreCase = true) || movie.status.contains("4K", ignoreCase = true) -> 8f
                    else -> 0f
                }
                val positionTie = (visible.size - index).toFloat() * 0.05f
                movie to (recencyBonus + hotStatusBonus + score * 2.5f + positionTie)
            }.sortedByDescending { it.second }.map { it.first }
        }
        RecommendationMode.HIDDEN_GEMS -> {
            val knownKeys = (watched + favorites).mapTo(hashSetOf()) { it.recommendationTitleKey() }
            visible.mapIndexed { index, movie ->
                val score = parseMovieScore(movie.score)
                val year = parseMovieYear(movie.year)
                val classicBonus = when {
                    year in 1980..(currentYear - 2) -> 22f
                    year == currentYear - 1 -> 8f
                    else -> 0f
                }
                val highScoreBonus = when {
                    score >= 8.2f -> 55f + (score - 8f) * 10f
                    score >= 7.5f -> 36f + (score - 7.5f) * 15f
                    score >= 6.8f -> 14f
                    else -> 0f
                }
                val nonTopBonus = if (index >= 4) 10f else 0f
                val unseenBonus = if (movie.recommendationTitleKey() !in knownKeys) 12f else -20f
                movie to (highScoreBonus + classicBonus + nonTopBonus + unseenBonus)
            }.sortedByDescending { it.second }.map { it.first }
        }
        RecommendationMode.SIMILAR -> {
            val anchor = similarAnchor ?: watched.firstOrNull() ?: favorites.firstOrNull() ?: visible.first()
            val anchorKey = anchor.recommendationTitleKey()
            val anchorGenres = metadataValues(anchor.genres).toSet()
            val anchorRegions = metadataValues(anchor.region).toSet()
            val anchorCredits = (metadataValues(anchor.director) + metadataValues(anchor.cast)).toSet()
            visible
                .filter { it.id != anchor.id && it.recommendationTitleKey() != anchorKey }
                .map { other ->
                    val commonGenres = metadataValues(other.genres).count { it in anchorGenres }
                    val sameCategory = if (anchor.category.isNotBlank() && other.category == anchor.category) 3 else 0
                    val commonRegion = metadataValues(other.region).count { it in anchorRegions }
                    val commonCredits = (metadataValues(other.director) + metadataValues(other.cast)).count { it in anchorCredits }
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

internal fun Movie.recommendationTitleKey(): Pair<String, String> {
    val normalizedTitle = Normalizer.normalize(title, Normalizer.Form.NFKC)
        .trim().lowercase().replace(recommendationWhitespace, " ")
    val normalizedYear = Normalizer.normalize(year, Normalizer.Form.NFKC).trim()
    return normalizedTitle to normalizedYear
}
