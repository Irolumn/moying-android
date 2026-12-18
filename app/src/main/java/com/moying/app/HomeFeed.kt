package com.moying.app

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import com.moying.app.RecommendationMode.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Calendar

internal data class FeedKey(val batch: Int, val mode: RecommendationMode, val anchorIndex: Int)
internal data class FeedResult(
    val key: FeedKey,
    val items: List<FeedPick>,
    val count: Int,
    val extras: List<Movie>,
    val feedback: RecommendationFeedbackSnapshot,
    val anchors: List<Movie>,
    val anchor: Movie?,
    val favoriteAnchor: Boolean,
    val sparsePages: Int = 0,
)

/** 和 HomeState 同寿命，离页时保留已排好的列表。只记录实际进入视口的影片，不记录离屏预加载。 */
internal class HomeFeed {
    var batch by mutableIntStateOf(0)
        private set
    var categoryPicks by mutableStateOf<List<Movie>?>(null)
    var companionPicks by mutableStateOf<List<Movie>?>(null)
    var waitingForUnmetered by mutableStateOf(false)
    val extras by derivedStateOf { mixPools(categoryPicks.orEmpty(), companionPicks.orEmpty()) }
    var result by mutableStateOf<FeedResult?>(null)
    private val recent = linkedSetOf<Pair<String, String>>()
    private var lastTop = emptyList<String>()
    fun newBatch() {
        lastTop = result?.items.orEmpty().take(6).map { it.movie.id }
        batch++
        categoryPicks = null
        companionPicks = null
        result = null
    }

    fun seen(films: List<Movie>) {
        for (film in films) {
            val key = film.recommendationTitleKey()
            recent.remove(key)
            recent.add(key)
        }
        while (recent.size > 240) recent.remove(recent.first())
    }

    fun impressions() = recent.toSet()
    fun previousTop() = lastTop

    /** 撤销只恢复本批次的顺序。期间若翻了页，保留新追加的条目。 */
    fun restoreOrder(before: FeedResult?, feedback: RecommendationFeedbackSnapshot) {
        val after = result ?: return
        if (before == null || before.key != after.key || before.feedback != feedback || before.count > after.count) return
        if (before.extras.any { it !in after.extras }) return
        val restored = (before.items + after.items).distinctBy { it.movie.recommendationTitleKey() }
        result = before.copy(items = restored, count = after.count, extras = after.extras)
    }
}

private val PrimarySupplementChannels = setOf("电影", "剧集", "动漫", "纪录片")

internal fun supplementalChannels(channels: List<CatalogChannel>, batch: Int, top: List<Movie>): List<CatalogChannel> {
    val groups = channels.filter { it.id != CatalogRecommend && standardChannel(it.label) != null }
        .distinctBy { standardChannel(it.label) }
    if (groups.isEmpty()) return emptyList()
    // 优先从电影/剧集/动漫/纪录片等主力影视频道补充首页候选，避免主动拉取整页综艺/短剧冲刷推荐流。
    val primary = groups.filter { standardChannel(it.label) in PrimarySupplementChannels }
    val activeGroups = if (primary.size >= 2) primary else groups
    val shift = batch % activeGroups.size
    val represented = top.take(8).mapTo(hashSetOf()) { standardChannel(it.category) }
    return (activeGroups.drop(shift) + activeGroups.take(shift))
        .sortedBy { standardChannel(it.label) in represented }
        .take(2)
}

/** 首页先显示主片单。同源主力分类轻量补充全网络可用（仅 1~2 次极小 JSON 请求），彻底摆脱移动网络下只吃采集站原始日更流。 */
@Composable
private fun SupplementHome(
    repository: TvBoxMovieRepository?, state: HomeState, active: Boolean, multiSource: Boolean,
) {
    val feed = state.feed
    val directory = state.catalog
    val ready = active && !state.catalogLoading && state.movies.isNotEmpty() && state.catalogKey.isRecommendation
    LaunchedEffect(state.catalogKey, feed.batch, ready, directory, multiSource) {
        feed.waitingForUnmetered = false
        if (!multiSource) feed.companionPicks = null
        if (!ready || repository == null) return@LaunchedEffect
        val source = state.sourceId
        val batch = feed.batch
        if (repository.sources.none { it.id == source && it.canRecommend() }) return@LaunchedEffect
        if (feed.categoryPicks != null && (!multiSource || feed.companionPicks != null)) return@LaunchedEffect
        delay(220)
        fun current() = batch == feed.batch && source == state.sourceId &&
            repository.sourceRevision == state.catalogKey.revision
        suspend fun fetch(query: SupplementQuery): List<Movie> {
            return SourceRequests.run(timeoutMillis = 5_000L) {
                repository.getCatalogMovies(query.sourceId, query.page, query.channelId, "", query.filters).items
            }
        }
        if (!current()) return@LaunchedEffect
        if (feed.categoryPicks == null) {
            val main = state.movies.toList()
            val queries = categoryQueries(source, directory, batch, main)
            val local = withContext(Dispatchers.Default) { loadSupplements(queries, main, 18, ::fetch) }
            if (!current()) return@LaunchedEffect
            feed.categoryPicks = local
        }
        if (multiSource && feed.companionPicks == null) {
            val queries = repository.recommendationQueries(source, batch)
            val existing = state.movies.toList() + feed.categoryPicks.orEmpty()
            val remote = withContext(Dispatchers.Default) { loadSupplements(queries, existing, 12, ::fetch) }
            if (current()) feed.companionPicks = remote
        }
    }
}

internal fun orderFeed(
    key: FeedKey, raw: List<Movie>, extras: List<Movie>, previous: FeedResult?, locked: Int,
    profile: ViewingProfile, feedback: RecommendationFeedbackSnapshot,
    recent: Set<Pair<String, String>>, lastTop: List<String>, now: Long,
): FeedResult {
    val same = previous?.takeIf {
        it.key == key && it.count <= raw.size &&
            (it.feedback == feedback || (it.feedback.dismissedCount < feedback.dismissedCount &&
                it.anchor?.let(feedback::isDismissed) != true))
    }
    // 追加页只计算新增部分。补充分类首次到达时只调整尚未展示的尾部。
    val append = same != null && same.extras == extras
    val prefix = when {
        append -> if (same!!.feedback == feedback) same.items else same.items.filterNot { feedback.isDismissed(it.movie) }
        same != null -> {
            // Disabling multi-source must remove those cards even if the visible prefix was locked.
            val retained = (raw + extras).mapTo(hashSetOf()) { it.id }
            same.items.take(locked).filter { it.movie.id in retained && !feedback.isDismissed(it.movie) }
        }
        else -> emptyList()
    }
    val skip = if (append) extras else prefix.map { it.movie }
    val ids = skip.mapTo(hashSetOf()) { it.id }
    val titles = skip.mapTo(hashSetOf()) { it.recommendationTitleKey() }
    fun eligible(movie: Movie) = !feedback.isDismissed(movie) &&
        ids.add(movie.id) && titles.add(movie.recommendationTitleKey())
    val choices = if (append) {
        // HomeState has already deduplicated the main catalog across pages.
        raw.drop(same!!.count).filter(::eligible)
    } else {
        val main = raw.filter(::eligible)
        val more = extras.filter(::eligible)
        if (key.mode == FOR_YOU) mixPools(main, more, stride = 2) else main + more
    }
    val anchors = (profile.watched + profile.favorites).distinctBy { it.recommendationTitleKey() }.take(12)
    val anchor = if (key.mode == SIMILAR) {
        same?.anchor?.takeIf { append || it in anchors || it in raw || it in extras }
            ?: anchors.getOrNull(key.anchorIndex % anchors.size.coerceAtLeast(1))
            ?: choices.maxByOrNull { parseMovieScore(it.score) }
    } else null
    val year = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.YEAR)
    val aged = feedback.aged(now)
    val picks = if (key.mode == FOR_YOU) {
        personalPicks(choices, profile, aged, now, year, key.batch * 31 + prefix.size, prefix.size)
    } else {
        curateRecommendations(choices, key.mode, profile.watched, profile.favorites, aged, anchor, year, now)
            .map { FeedPick(it) }
    }
    val ordered = if (key.mode == FOR_YOU && (recent.isNotEmpty() || lastTop.isNotEmpty())) {
        val (fresh, repeats) = picks.partition { it.movie.id !in lastTop && it.movie.recommendationTitleKey() !in recent }
        if (fresh.isEmpty() && prefix.isEmpty() && repeats.firstOrNull()?.movie?.id == lastTop.firstOrNull() && repeats.size > 1)
            repeats.drop(1) + repeats.first()
        else fresh + repeats
    } else picks
    val sparsePages = when {
        !append || picks.size >= 3 -> 0
        raw.size > same!!.count -> same.sparsePages + 1
        else -> same.sparsePages
    }
    return FeedResult(key, prefix + ordered, raw.size, extras, feedback, anchors, anchor,
        anchor != null && anchor in profile.favorites && anchor !in profile.watched, sparsePages)
}

@Composable
internal fun rememberHomeFeed(
    repository: MovieRepository, state: HomeState, mode: RecommendationMode, anchorIndex: Int,
    feedback: RecommendationFeedbackSnapshot, active: Boolean, multiSource: Boolean,
): FeedResult? {
    if (!state.catalogKey.isRecommendation) return null
    val tvBox = repository as? TvBoxMovieRepository
    SupplementHome(tvBox, state, active, multiSource)
    val stats = WatchStatsStore.get(LocalContext.current)
    val feed = state.feed
    val key = FeedKey(feed.batch, mode, if (mode == SIMILAR) anchorIndex else 0)
    val raw = state.movies.toList()
    val extra = if (multiSource) feed.extras else feed.categoryPicks.orEmpty()
    val result = feed.result?.takeIf { it.key == key }
    LaunchedEffect(key, raw, extra, feedback) {
        if (raw.isEmpty() || (result != null && result.count == raw.size && result.extras == extra && result.feedback == feedback)) return@LaunchedEffect
        val locked = if (state.gridState.isScrollInProgress) Int.MAX_VALUE else
            state.gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        val recent = feed.impressions()
        val previousTop = feed.previousTop()
        val history = repository.history.take(64)
        val favorites = tvBox?.favorites.orEmpty()
        val next = withContext(Dispatchers.Default) {
            val now = System.currentTimeMillis()
            val records = history.mapNotNull { record -> repository.getMovie(record.movieId)?.let { record to it } }
            val profile = viewingProfile(records, stats.viewingDays(), favorites, feedback, now)
            orderFeed(key, raw, extra, result, locked, profile, feedback, recent, previousTop, now)
        }
        if (feed.batch == key.batch) feed.result = next
    }
    LaunchedEffect(active, result) {
        if (!active || result == null) return@LaunchedEffect
        snapshotFlow {
            state.gridState.layoutInfo.visibleItemsInfo.mapNotNull { cell ->
                result.items.getOrNull(cell.index - 1)?.movie?.takeIf { it.id == cell.key }
            }
        }.collect { feed.seen(it) }
    }
    return result
}
