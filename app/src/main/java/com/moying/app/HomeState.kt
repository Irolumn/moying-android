package com.moying.app

import android.content.Context
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.IOException

/** Daily picks use the latest unfiltered home batch, never the transient search list. */
internal class MomoRecommendationPool(private val homeChannel: String) {
    private var owner: HomeState.CatalogKey? = null
    var movies by mutableStateOf<List<Movie>>(emptyList())
        private set

    fun navigate(key: HomeState.CatalogKey) {
        val old = owner
        if (old == null || old.sourceId != key.sourceId || old.revision != key.revision) movies = emptyList()
        owner = key
    }

    fun homeKey(key: HomeState.CatalogKey) =
        HomeState.CatalogKey(key.sourceId, homeChannel, "", key.revision)

    fun publish(key: HomeState.CatalogKey, snapshot: List<Movie>) {
        val active = owner ?: return
        if (key != homeKey(active)) return
        // SnapshotStateList.toList() already gives an immutable snapshot. Bound references
        // retained across searches so catalog compaction can still release old pages.
        movies = if (snapshot.size <= 240) snapshot else snapshot.takeLast(240)
    }
}

/** 由 Main 常驻持有；页面离开 Composition 时仍保留片单、分页和滚动位置。 */
@Stable
class HomeState internal constructor(
    sourceId: String,
    category: String,
    private val initialCatalog: SourceCatalog,
    val gridState: LazyGridState,
    private val scope: CoroutineScope,
    private val appContext: Context? = null,
) {
    internal data class CatalogKey(
        val sourceId: String,
        val category: String,
        val query: String,
        val revision: Int = 0,
        val filters: Map<String, String> = emptyMap(),
    ) {
        val isRecommendation: Boolean
            get() = category == CatalogRecommend && query.isBlank() && filters.isEmpty()
    }
    internal var catalogKey by mutableStateOf(CatalogKey(sourceId, category, ""))
        private set
    val sourceId: String get() = catalogKey.sourceId
    val category: String get() = catalogKey.category
    val query: String get() = catalogKey.query
    internal val filters: Map<String, String> get() = catalogKey.filters
    internal var catalog by mutableStateOf(initialCatalog)
        private set
    internal var catalogLoading by mutableStateOf(true)
        private set
    internal var catalogError by mutableStateOf<String?>(null)
        private set
    internal var catalogDiscoveryReady by mutableStateOf(false)
        private set
    internal var catalogRetry by mutableIntStateOf(0)
        private set
    val movies = mutableStateListOf<Movie>()
    private val recommendations = MomoRecommendationPool(initialCatalog.channels.first().id).apply {
        navigate(catalogKey)
    }
    internal val recommendationCatalog: List<Movie> get() = recommendations.movies

    /** A source may be switched with an active search, or a search may win the cold-start race. */
    internal suspend fun ensureRecommendationCatalog(repository: MovieRepository) {
        val active = catalogKey
        val home = recommendations.homeKey(active)
        if (active == home || recommendationCatalog.isNotEmpty()) return
        val tvBox = repository as? TvBoxMovieRepository
        val page = try {
            SourceRequests.run(timeoutMillis = 5_000L) {
                if (tvBox == null) repository.getMovies(Catalog.FirstPage, home.category)
                else tvBox.getCatalogMovies(home.sourceId, Catalog.FirstPage, home.category, "", emptyMap())
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // An optional recommendation failure must not alter search results or their retry state.
            return
        }
        if (catalogKey != active || recommendationCatalog.isNotEmpty() ||
            (tvBox != null && tvBox.sourceRevision != home.revision)) return
        recommendations.publish(home, page.items.distinctBy { it.recommendationTitleKey() })
    }

    internal val feed = HomeFeed()
    private val searchHistoryStore = mutableStateListOf<String>().apply {
        val raw = appContext?.getSharedPreferences(SEARCH_HISTORY_PREFS, Context.MODE_PRIVATE)
            ?.getString(SEARCH_HISTORY_KEY, null).orEmpty()
        raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_SEARCH_HISTORY).forEach(::add)
    }
    internal val searchHistory: List<String> get() = searchHistoryStore

    internal fun recordSearchHistory(term: String) {
        val cleaned = term.trim()
        if (cleaned.isEmpty()) return
        searchHistoryStore.removeAll { it.equals(cleaned, ignoreCase = true) }
        searchHistoryStore.add(0, cleaned)
        while (searchHistoryStore.size > MAX_SEARCH_HISTORY) searchHistoryStore.removeAt(searchHistoryStore.lastIndex)
        persistSearchHistory()
    }

    internal fun removeSearchHistory(term: String) {
        if (searchHistoryStore.removeAll { it.equals(term, ignoreCase = true) }) persistSearchHistory()
    }

    internal fun clearSearchHistory() {
        if (searchHistoryStore.isEmpty()) return
        searchHistoryStore.clear()
        persistSearchHistory()
    }

    internal fun reloadSearchHistory() {
        val raw = appContext?.getSharedPreferences(SEARCH_HISTORY_PREFS, Context.MODE_PRIVATE)
            ?.getString(SEARCH_HISTORY_KEY, null).orEmpty()
        searchHistoryStore.clear()
        raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(MAX_SEARCH_HISTORY).forEach(searchHistoryStore::add)
    }

    private fun persistSearchHistory() {
        appContext?.getSharedPreferences(SEARCH_HISTORY_PREFS, Context.MODE_PRIVATE)
            ?.edit()?.putString(SEARCH_HISTORY_KEY, searchHistoryStore.joinToString("\n"))?.apply()
    }

    internal val searchSuggestions by derivedStateOf {
        val keyword = query.trim()
        if (keyword.isEmpty()) emptyList() else movies
            .map { it.title.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
            .sortedBy { !it.startsWith(keyword, ignoreCase = true) }
            .take(4)
    }
    internal data class OtherSourceMatch(val source: TvBoxSource, val movie: Movie)
    internal data class SearchGroup(val matches: List<OtherSourceMatch>) {
        val first get() = matches.first()
    }
    private val searchGroups = mutableStateListOf<SearchGroup>()
    internal val crossSourceGroups: List<SearchGroup> get() = searchGroups
    private val groupIndices = hashMapOf<String, Int>()
    private var searchOrigin: TvBoxSource? = null

    // 按首次到达的位置合并；后来的片源只补充已有行，不移动用户正在看的结果。
    private fun appendMatches(source: TvBoxSource, items: List<Movie>) {
        for (movie in items) {
            val key = movie.workKey()
            val index = groupIndices.getOrPut(key) { searchGroups.size }
            val match = OtherSourceMatch(source, movie)
            if (index == searchGroups.size) {
                searchGroups.add(SearchGroup(listOf(match)))
            } else {
                val group = searchGroups[index]
                if (group.matches.none { it.movie.id == movie.id }) {
                    searchGroups[index] = SearchGroup(group.matches + match)
                }
            }
        }
    }
    internal var crossSourceTotal by mutableIntStateOf(0)
        private set
    internal var crossSourceCompleted by mutableIntStateOf(0)
        private set
    internal var crossSourceFailed by mutableIntStateOf(0)
        private set
    internal var crossSourceRunning by mutableStateOf(false)
        private set
    internal var crossSourceStopped by mutableStateOf(false)
        private set
    private var crossSourceJob: Job? = null
    private val seenMovieIds = hashSetOf<String>()
    private val seenRecommendationTitles = hashSetOf<Pair<String, String>>()
    private val revealedRecommendationIds = hashSetOf<String>()
    private var consecutiveEmptyPages = 0
    internal var refreshRequested by mutableStateOf(false)
        private set
    internal var replacingRecommendations by mutableStateOf(false)
        private set
    internal val canReplaceRecommendations: Boolean
        get() = catalogKey.isRecommendation && movies.isNotEmpty() &&
            (hasMore || loadedPage > Catalog.FirstPage || replacingRecommendations || feed.extras.isNotEmpty())
    var page by mutableIntStateOf(Catalog.FirstPage)
        private set
    var loadedPage by mutableIntStateOf(Catalog.FirstPage - 1)
        private set
    var hasMore by mutableStateOf(false)
        private set
    var loading by mutableStateOf(true)
        internal set
    var loadError by mutableStateOf<String?>(null)
        internal set
    internal var retry by mutableIntStateOf(0)
        private set
    internal var scrollReset by mutableIntStateOf(0)
        private set
    var sourceTitle by mutableStateOf("")
    var sourceUrl by mutableStateOf("")
    var importText by mutableStateOf("")
    var importMessage by mutableStateOf<String?>(null)
    var importBusy by mutableStateOf(false)
        private set
    val sourceChecks = mutableStateMapOf<String, SourceCheckResult>()
    // false 表示排队，true 表示已开始请求；确认结果与临时排队状态分开保存。
    val pendingSourceChecks = mutableStateMapOf<String, Boolean>()
    var sourceCheckRunning by mutableStateOf(false)
        private set
    var sourceCheckCompleted by mutableIntStateOf(0)
        private set
    var sourceCheckTotal by mutableIntStateOf(0)
        private set
    var sourceCheckAvailable by mutableIntStateOf(0)
        private set
    var sourceCheckStopped by mutableStateOf(false)
        private set
    private var sourceCheckJob: Job? = null

    fun selectSource(id: String) = sourceChanged(catalogKey.revision, id)

    fun selectCategory(value: String) {
        if (value == category || catalog.channels.none { it.id == value }) return
        changeCatalog(catalogKey.copy(category = value, filters = emptyMap()))
    }

    internal fun setFilter(key: String, value: String) {
        val facet = catalog.facets(category, filters).firstOrNull { it.key == key } ?: return
        if (value != facet.defaultValue && facet.options.none { it.value == value }) return
        val base = if (key == CatalogSubtype) emptyMap() else filters
        val updated = if (value == facet.defaultValue) base - key else base + (key to value)
        changeCatalog(catalogKey.copy(filters = updated), scrollToTop = gridState.firstVisibleItemIndex != 0)
    }

    internal fun resetFilters() =
        changeCatalog(catalogKey.copy(filters = emptyMap()), scrollToTop = gridState.firstVisibleItemIndex != 0)

    internal var filmQuery by mutableStateOf(parseFilmQuery(""))
        private set

    fun setQuery(value: String) {
        filmQuery = parseFilmQuery(value)
        changeCatalog(catalogKey.copy(query = filmQuery.keyword))
    }

    /** 检索导演/演员作品：自动清除旧频道与多维筛选限制，并立即触发全源聚合（弥补仅索引片名的 CMS 站点）。 */
    internal fun searchPerson(personName: String, repository: TvBoxMovieRepository? = null) {
        val cleaned = parseCreditNames(personName, limit = 1).firstOrNull() ?: personName.trim()
        if (cleaned.isEmpty()) return
        recordSearchHistory(cleaned)
        changeCatalog(
            catalogKey.copy(
                category = CatalogRecommend,
                query = cleaned,
                filters = emptyMap(),
            ),
        )
        if (repository != null && repository.sources.any { it.id != sourceId }) {
            searchOtherSources(repository)
        }
    }

    internal fun sourceChanged(revision: Int, selectedSourceId: String) {
        if (sourceId == selectedSourceId && catalogKey.revision == revision) return
        catalog = initialCatalog
        catalogLoading = true
        catalogError = null
        catalogDiscoveryReady = false
        changeCatalog(catalogKey.copy(sourceId = selectedSourceId, category = initialCatalog.channels.first().id,
            revision = revision, filters = emptyMap()))
    }

    internal fun beginCatalogDiscovery() { catalogDiscoveryReady = true }

    internal fun retryCatalog() {
        catalogLoading = true
        catalogError = null
        catalogRetry++
    }

    internal fun acceptCatalog(directory: SourceCatalog) {
        catalog = directory
        catalogLoading = false
        catalogError = null
    }

    internal fun failCatalog() {
        catalogLoading = false
        catalogError = "分类暂时无法加载"
    }

    /** 输入：海报影片ID；输出：仅本片单首次出现为true，切换导航不重播透明入场。 */
    internal fun markRecommendationShown(movieId: String): Boolean = revealedRecommendationIds.add(movieId)

    private fun changeCatalog(next: CatalogKey, scrollToTop: Boolean = true) {
        if (next == catalogKey) return
        refreshRequested = false
        resetCrossSourceSearch()
        if (filmQuery.keyword != next.query) filmQuery = parseFilmQuery(next.query)
        catalogKey = next
        recommendations.navigate(next)
        page = Catalog.FirstPage
        loadedPage = Catalog.FirstPage - 1
        hasMore = false
        replacingRecommendations = false
        clearMovies()
        loading = true
        loadError = null
        if (scrollToTop) scrollReset++
    }

    private fun clearMovies() {
        feed.newBatch()
        consecutiveEmptyPages = 0
        movies.clear()
        seenMovieIds.clear()
        seenRecommendationTitles.clear()
        revealedRecommendationIds.clear()
    }

    internal fun accept(chunk: MoviePage, requestedPage: Int) {
        refreshRequested = false
        // An empty page from a remote source still advances pagination, but keeps the current batch visible.
        val replace = replacingRecommendations && chunk.items.isNotEmpty()
        if (replace || (requestedPage == Catalog.FirstPage && !replacingRecommendations)) clearMovies()
        val isRecommendation = catalogKey.isRecommendation
        val unique = chunk.items.filter { movie ->
            seenMovieIds.add(movie.id) &&
                (!isRecommendation || seenRecommendationTitles.add(movie.recommendationTitleKey()))
        }
        movies.addAll(unique)
        recommendations.publish(catalogKey, movies.toList())
        searchOrigin?.let { appendMatches(it, unique) }
        loadedPage = requestedPage
        // 部分 CMS 忽略页码且没有 pagecount，列表不增长时避免在页尾持续发请求。
        consecutiveEmptyPages = if (unique.isEmpty()) consecutiveEmptyPages + 1 else 0
        hasMore = chunk.hasMore && consecutiveEmptyPages < 2
        replacingRecommendations = false
        if (replace) scrollReset++
    }

    internal fun replaceRecommendations() {
        if (!canReplaceRecommendations || loading) return
        val next = if (replacingRecommendations) page else if (hasMore) loadedPage + 1 else Catalog.FirstPage
        replacingRecommendations = true
        loading = true
        loadError = null
        if (next == page) retry++ else page = next
    }

    fun nextPage() {
        if (!loading && loadError == null && hasMore && loadedPage >= Catalog.FirstPage) {
            loading = true
            page = loadedPage + 1
        }
    }

    fun retryLoad() { loading = true; retry++ }

    /** 手动下拉或重按首页底栏触发当前列表刷新。 */
    fun refresh() {
        if (loading) return
        resetCrossSourceSearch()
        page = Catalog.FirstPage
        loadedPage = Catalog.FirstPage - 1
        hasMore = false
        replacingRecommendations = false
        refreshRequested = true
        loading = true
        loadError = null
        retry++
    }

    /** 只要有搜索词即可一键聚合检索其他片源，不再要求当前源必须 0 结果。 */
    internal fun searchOtherSources(repository: TvBoxMovieRepository) {
        if (query.isBlank() || crossSourceRunning || repository.sourceRevision != catalogKey.revision) return
        val targets = repository.preferredSources(repository.sources.filterNot { it.id == sourceId })
        if (targets.isEmpty()) return
        val keyword = query.trim()
        resetCrossSourceSearch()
        searchOrigin = repository.sources.firstOrNull { it.id == sourceId }
        searchOrigin?.let { appendMatches(it, movies) }
        // 0ms 即时注入全部已缓存片库/收藏/历史中通过片名、导演或主演命中的作品，并准确归属真实片源。
        repository.searchCachedMatchesAcrossSources(keyword).forEach { (owner, movie) ->
            appendMatches(owner, listOf(movie))
        }
        crossSourceTotal = targets.size
        crossSourceRunning = true
        crossSourceJob = scope.launch {
            val slots = Semaphore(CROSS_SOURCE_CONCURRENCY)
            coroutineScope {
                for (source in targets) launch {
                    slots.withPermit {
                        val page = try {
                            SourceRequests.run {
                                repository.getCatalogMovies(
                                    source.id, Catalog.FirstPage, CatalogRecommend, keyword, emptyMap(),
                                )
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                        currentCoroutineContext().ensureActive()
                        if (repository.sourceRevision != catalogKey.revision) return@withPermit
                        if (page == null) {
                            crossSourceFailed++
                        } else {
                            appendMatches(source, page.items)
                        }
                        crossSourceCompleted++
                    }
                }
            }
            crossSourceRunning = false
            crossSourceJob = null
        }
    }

    internal fun cancelCrossSourceSearch() {
        if (!crossSourceRunning) return
        crossSourceJob?.cancel()
        crossSourceJob = null
        crossSourceRunning = false
        crossSourceStopped = true
    }

    internal fun resetCrossSourceSearch() {
        crossSourceJob?.cancel()
        crossSourceJob = null
        searchOrigin = null
        groupIndices.clear()
        searchGroups.clear()
        crossSourceTotal = 0
        crossSourceCompleted = 0
        crossSourceFailed = 0
        crossSourceRunning = false
        crossSourceStopped = false
    }

    /** 输入：检测接口和本次片源快照；输出：最多三个并发结果，不切源、不写观看记录。 */
    fun checkSources(repository: SourceAvailabilityRepository, sources: List<TvBoxSource>) {
        if (importBusy || sourceCheckRunning) return
        val targets = sources.distinctBy { it.id }.toList()
        if (targets.isEmpty()) return
        sourceCheckRunning = true
        sourceCheckStopped = false
        sourceCheckCompleted = 0
        sourceCheckTotal = targets.size
        sourceCheckAvailable = 0
        pendingSourceChecks.clear()
        targets.forEach { pendingSourceChecks[it.id] = false }
        sourceCheckJob = scope.launch {
            try {
                val slots = Semaphore(SOURCE_CHECK_CONCURRENCY)
                coroutineScope {
                    targets.forEach { source ->
                        launch {
                            slots.withPermit {
                                pendingSourceChecks[source.id] = true
                                val started = android.os.SystemClock.elapsedRealtime()
                                val result = try {
                                    repository.checkSource(source)
                                } catch (cancelled: CancellationException) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    SourceCheckResult(source.id, SourceAvailability.FAILED,
                                        android.os.SystemClock.elapsedRealtime() - started,
                                        "本次检测未完成，请稍后重试", System.currentTimeMillis())
                                }
                                currentCoroutineContext().ensureActive()
                                sourceChecks[source.id] = result
                                sourceCheckCompleted++
                                if (result.status == SourceAvailability.AVAILABLE) sourceCheckAvailable++
                                pendingSourceChecks.remove(source.id)
                            }
                        }
                    }
                }
            } finally {
                // 取消保留已确认结果，不把排队/取消的站点伪装为检测失败。
                pendingSourceChecks.clear()
                sourceCheckRunning = false
                sourceCheckJob = null
            }
        }
    }

    /** 输入：用户停止操作；输出：取消请求和排队任务，保留已经完成的结果。 */
    fun cancelSourceChecks() {
        if (!sourceCheckRunning) return
        sourceCheckStopped = true
        sourceCheckJob?.cancel()
    }

    /** 删除后同步切换片单，丢弃此源的检测结果和过期的检测汇总。 */
    fun deleteSource(repository: TvBoxMovieRepository, id: String): Boolean {
        if (importBusy || sourceCheckRunning) return false
        val source = repository.sources.firstOrNull { it.id == id } ?: return false
        if (!repository.deleteSource(id)) return false
        sourceChecks.remove(id)
        pendingSourceChecks.remove(id)
        refreshAfterSourceDeletion(repository)
        importMessage = "已删除「${source.name}」"
        return true
    }

    fun clearNetworkSources(repository: TvBoxMovieRepository): Boolean {
        if (importBusy || sourceCheckRunning) return false
        val removed = repository.clearNetworkSources()
        if (removed == 0) return false
        sourceChecks.clear()
        pendingSourceChecks.clear()
        refreshAfterSourceDeletion(repository)
        importMessage = "已清空 $removed 个网络片源"
        return true
    }

    private fun refreshAfterSourceDeletion(repository: TvBoxMovieRepository) {
        sourceCheckCompleted = 0
        sourceCheckTotal = 0
        sourceCheckAvailable = 0
        sourceCheckStopped = false
        sourceChanged(repository.sourceRevision, repository.selectedSourceId)
    }

    /** scope 在 Main 中创建；收起面板或进入播放器不会留下半途取消的导入。 */
    fun importSources(action: suspend () -> SourceImportResult) {
        if (importBusy || sourceCheckRunning) return
        importBusy = true
        importMessage = null
        scope.launch {
            try {
                val result = action()
                importMessage = result.message.takeIf { it.isNotBlank() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                importMessage = error.message?.takeIf { it.isNotBlank() } ?: "导入失败，请检查地址或文件内容"
            } finally {
                importBusy = false
            }
        }
    }

    private companion object {
        const val CROSS_SOURCE_CONCURRENCY = 3
        const val SOURCE_CHECK_CONCURRENCY = 3
        const val SEARCH_HISTORY_PREFS = "moying-search-history"
        const val SEARCH_HISTORY_KEY = "queries"
        const val MAX_SEARCH_HISTORY = 12
    }
}

/** 判断是否属于冷启动网络抖动/超时/断连等可瞬时重试的 IO 异常。 */
internal fun isTransientLoadError(error: Throwable): Boolean =
    error is IOException || error.cause is IOException

/** 首屏冷启动瞬时网络异常自动静默重试一次，避免用户每次冷启动都要手动点「点击重试」。 */
internal suspend fun <T> runWithTransientRetry(
    allowRetry: Boolean,
    retryDelayMillis: Long = 550L,
    block: suspend () -> T,
): T {
    try {
        return block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (firstError: Exception) {
        if (!allowRetry || !isTransientLoadError(firstError)) throw firstError
        delay(retryDelayMillis)
        return block()
    }
}

/** 加载工作也常驻 Main；回到首页时已完成的页不会再请求，更不会清空首屏。 */
@Composable
fun rememberHomeState(repository: MovieRepository): HomeState {
    val gridState = rememberLazyGridState()
    val scope = rememberCoroutineScope()
    val appContext = LocalContext.current.applicationContext
    val proxyManager = remember(appContext) { ProxyAcceleratorManager.get(appContext) }
    val tvBox = repository as? TvBoxMovieRepository
    val state = remember(repository, gridState, scope, appContext) {
        val directory = if (tvBox == null) {
            SourceCatalog(repository.categories.map { CatalogChannel(it, it) })
        } else SourceCatalog.Recommendation
        HomeState(tvBox?.selectedSourceId.orEmpty(), directory.channels.first().id, directory, gridState, scope, appContext)
    }
    var routeRevision by remember { mutableIntStateOf(0) }
    DisposableEffect(scope) {
        val onRouteChanged: () -> Unit = { scope.launch { routeRevision++ } }
        MoyingProxySelector.addRouteChangeListener(onRouteChanged)
        MoyingHostsDns.addChangeListener(onRouteChanged)
        onDispose {
            MoyingProxySelector.removeRouteChangeListener(onRouteChanged)
            MoyingHostsDns.removeChangeListener(onRouteChanged)
        }
    }
    LaunchedEffect(routeRevision) {
        if (routeRevision > 0 && state.movies.isEmpty() && state.loadError != null && !state.loading) {
            state.retryLoad()
        }
    }
    val sourceRevision = tvBox?.sourceRevision ?: 0
    LaunchedEffect(sourceRevision) { state.sourceChanged(sourceRevision, tvBox?.selectedSourceId.orEmpty()) }
    val sourceId = state.sourceId
    val revision = state.catalogKey.revision
    val discoveryReady = state.catalogDiscoveryReady
    LaunchedEffect(sourceId, revision, discoveryReady, state.catalogRetry) {
        if (!discoveryReady) return@LaunchedEffect
        try {
            val directory = if (tvBox == null) state.catalog else runWithTransientRetry(allowRetry = true) {
                SourceRequests.run { tvBox.getSourceCatalog(sourceId) }
            }
            if (state.sourceId == sourceId && state.catalogKey.revision == revision) state.acceptCatalog(directory)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            if (state.sourceId == sourceId && state.catalogKey.revision == revision) state.failCatalog()
        }
    }
    LaunchedEffect(state.scrollReset) { gridState.scrollToItem(Catalog.FirstPage) }
    LaunchedEffect(state.catalogKey, state.page, state.retry) {
        val key = state.catalogKey
        val requestedPage = state.page
        val replacing = state.replacingRecommendations
        val refresh = state.refreshRequested
        if (requestedPage <= state.loadedPage && !replacing) return@LaunchedEffect
        state.loading = true
        state.loadError = null
        try {
            if (key.query.isNotEmpty()) delay(Theme.Motion.SearchDebounceMillis)
            if (requestedPage == Catalog.FirstPage && !refresh) {
                proxyManager.awaitInitialStartup()
            }
            val allowTransientRetry = requestedPage == Catalog.FirstPage && state.movies.isEmpty() && !refresh
            val chunk = runWithTransientRetry(allowRetry = allowTransientRetry) {
                SourceRequests.run {
                    if (tvBox == null) repository.getMovies(requestedPage, key.category, key.query)
                    else tvBox.getCatalogMovies(key.sourceId, requestedPage, key.category, key.query, key.filters, refresh)
                }
            }
            if (state.catalogKey == key) {
                state.accept(chunk, requestedPage)
                // 当前源检索关键词（如导演/演员名）返回 0 结果时，自动启动全源聚合，避免仅索引片名的站点陷入空页死胡同。
                if (requestedPage == Catalog.FirstPage &&
                    key.query.isNotBlank() &&
                    !refresh &&
                    state.movies.isEmpty() &&
                    tvBox != null &&
                    tvBox.sources.any { it.id != key.sourceId } &&
                    state.crossSourceTotal == 0 &&
                    !state.crossSourceRunning
                ) {
                    state.searchOtherSources(tvBox)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (state.catalogKey == key) state.loadError = if (refresh && state.movies.isNotEmpty()) {
                "刷新失败，已保留原片单"
            } else if (replacing) {
                "暂时无法换一批，可重试"
            } else {
                "片源暂时不可用，可切换片源或点击重试"
            }
        } finally {
            if (state.catalogKey == key) {
                state.loading = false
                state.beginCatalogDiscovery()
            }
        }
    }
    return state
}
