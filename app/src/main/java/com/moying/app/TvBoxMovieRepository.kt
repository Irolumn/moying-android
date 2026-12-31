package com.moying.app

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class TvBoxSource(
    val id: String,
    val name: String,
    val api: String,
    val type: Int = 1,
    val origin: String = "",
    val format: String = "cms",
    val playbackHeaders: Map<String, String> = emptyMap(),
    val playbackResolver: PlaybackResolver? = null,
    val playbackResolversByFlag: Map<String, PlaybackResolver> = emptyMap(),
)

/** 只决定先请求哪些站点，不重排已展示的结果，也不把目录可达当作影片可播放。 */
internal fun prioritizeSources(
    sources: List<TvBoxSource>,
    recent: List<WatchHistory>,
    checks: Map<String, SourceCheckResult>,
    now: Long,
): List<TvBoxSource> {
    val played = recent.asSequence().filter {
        it.positionMillis >= 10_000L && now - it.watchedAt in 0L..14L * 86_400_000L
    }.take(32).map { it.movieId }.toList()
    val scores = sources.associate { source ->
        val check = checks[source.id]?.takeIf { now - it.checkedAtMillis in 0L..1_800_000L }
        val used = played.any { it.startsWith("tvbox:${source.id}:") || it.startsWith("xbpq:${source.id}:") }
        val tier = when {
            check?.status == SourceAvailability.FAILED || check?.status == SourceAvailability.UNSUPPORTED -> 3
            used -> 0
            check?.status == SourceAvailability.AVAILABLE -> 1
            else -> 2
        }
        source.id to (tier to (check?.latencyMillis ?: Long.MAX_VALUE))
    }
    return sources.sortedWith(compareBy({ scores.getValue(it.id).first }, { scores.getValue(it.id).second }))
}

/** 直接兼容 AppleCMS JSON/XML 与 M3U；不执行 TVBox Spider/Jar。网络由调用方调度到 IO。 */
class TvBoxMovieRepository(context: Context) : MovieRepository, SourceAvailabilityRepository {
    private val appContext = context.applicationContext
    private val local = SourceMovieRepository(appContext)
    private val preferences = appContext.getSharedPreferences("moying_tvbox_v1", Context.MODE_PRIVATE)
    // 单独一份小文件，避免 SharedPreferences 每次推进几秒就重写所有剧集 URL。
    private val progress = appContext.getSharedPreferences(PROGRESS_STORE, Context.MODE_PRIVATE)
    internal val replayJournal = EpisodeJournal(appContext.getSharedPreferences("moying-meal-replay", Context.MODE_PRIVATE))
    internal val journal = EpisodeJournal(appContext.getSharedPreferences(EPISODE_STORE, Context.MODE_PRIVATE))
    private var persistedHead: WatchHistory? = null
    private var persistedEntry: Entry? = null
    private val deletedSourceKeys = mutableSetOf<String>()
    internal val defaultFeed = DefaultSourceFeed(appContext)
    private val bundledSites by lazy {
        appContext.assets.open("TvBoxSources.json").bufferedReader().use { readSources(JSONObject(it.readText()).getJSONArray("sites")) }
    }
    private data class Entry(val movie: Movie, val routes: List<PlaybackRoute>)
    private val library = ConcurrentHashMap<String, Entry>()
    // The order in a live catalogue can change after a refresh. Keep the exact route used for a save.
    private val watchedEntries = ConcurrentHashMap<String, Entry>()
    private val pages = recentPages<String, MoviePage>(16)
    private val playlists = recentPages<String, List<Movie>>(3)
    private val types = ConcurrentHashMap<String, Map<String, String>>()
    private val cmsCatalogs = ConcurrentHashMap<String, CmsSourceCatalog>()
    private val xbpqRules = ConcurrentHashMap<String, XbpqRule>()
    private val xbpqCatalogs = ConcurrentHashMap<String, SourceCatalog>()
    private data class XbpqDetailRef(val source: TvBoxSource, val detailUrl: String)
    private val xbpqDetails = ConcurrentHashMap<String, XbpqDetailRef>()
    private data class ObservedCatalog(
        val categories: List<SourceCmsCategory>,
        val facets: Map<String, List<CatalogFacet>>,
    )
    private val observedCatalogs = ConcurrentHashMap<String, ObservedCatalog>()
    private data class CatalogPageKey(
        val sourceId: String,
        val page: Int,
        val type: String?,
        val query: String,
        val filters: Map<String, String>,
    )
    private val catalogPages = recentPages<CatalogPageKey, MoviePage>(32)
    private var nextSweepSize = 512
    private val alternateIds = hashSetOf<String>()
    private var activeLookups by mutableIntStateOf(0)
    internal val catalogBusy: Boolean get() = activeLookups != 0
    private val records = mutableStateListOf<WatchHistory>()
    private var historyEpoch = 0L
    private val favoriteEntries = mutableStateOf<List<Entry>>(emptyList())
    internal var newEpisodes by mutableStateOf<Set<String>>(emptySet())
        private set
    internal var checkingFavorites by mutableStateOf(false)
        private set
    internal var favoriteCheckMessage by mutableStateOf("")
        private set
    private val sourceState = mutableStateOf<List<TvBoxSource>>(emptyList())
    private val selectedState = mutableStateOf("")
    private val revisionState = mutableIntStateOf(0)
    override val categories = local.categories
    // Keep every old source snapshot. Only the UI projection is grouped.
    private var index by mutableStateOf(WorkIndex(emptyList()))
    private var indexEpoch = 0L
    private val recordById by derivedStateOf { records.associateBy { it.movieId } }
    private val favoriteById by derivedStateOf { favoriteEntries.value.associateBy { it.movie.id } }
    override val history: List<WatchHistory> by derivedStateOf {
        index.historyIds.mapNotNull { id -> historyFor(id) ?: recordById[id]?.withLabel(watchedEntries[id]?.routes.orEmpty()) }
    }
    val favorites: List<Movie> by derivedStateOf { index.favoriteIds.mapNotNull { favoriteById[it]?.movie } }

    private fun rebuildIndex() {
        val rows = workVersions(records.toList(), favoriteEntries.value.map { it.movie }) { id ->
            watchedEntries[id]?.movie ?: getMovie(id)
        }
        val epoch = ++indexEpoch
        index = WorkIndex(rows)
        WorkDatabase.submit(appContext, rows) { stored ->
            synchronized(this) {
                if (epoch == indexEpoch) Snapshot.withMutableSnapshot { index = stored }
            }
        }
    }

    internal fun aliases(id: String): Set<String> = index.aliases(id, getMovie(id))
    internal fun favoriteId(id: String): String? = index.favorite(id, getMovie(id))
    internal fun latestFor(id: String): WatchHistory? =
        index.latest(id, getMovie(id))?.let { recordById[it] }

    override fun historyFor(id: String): WatchHistory? {
        val last = latestFor(id) ?: return null
        val routes = getPlaybackRoutes(id)
        val saved = watchedEntries[last.movieId]
        if (last.movieId == id && (saved == null || saved === library[id])) return last.withLabel(routes)
        val from = saved?.movie ?: getMovie(last.movieId) ?: return null
        val to = getMovie(id) ?: return null
        val oldRoutes = saved?.routes ?: getPlaybackRoutes(from.id)
        if (last.movieId == id) {
            val previous = oldRoutes.firstOrNull { it.id == last.routeId } ?: oldRoutes.firstOrNull()
            val current = routes.firstOrNull { it.id == previous?.id }
            val label = previous?.item(last.episode)?.name
            if (label != null && current?.item(last.episode)?.name == label) return last.withLabel(routes)
        }
        return projectHistory(last, from, oldRoutes, to, routes)?.withLabel(routes)
    }

    /** Read progress in the destination's numbering. Old untimed rows prefer an exact local hit. */
    internal fun episodeProgress(id: String, routeId: String, number: Int): EpisodeProgress? {
        val direct = journal.read(id, routeId, number)
        val target = getMovie(id) ?: return direct
        val route = getPlaybackRoutes(id).firstOrNull { it.id == routeId } ?: return direct
        val track = route.item(number) ?: return direct
        val key = track.transferKey(target, route.episodes.size == 1) ?: return direct
        if (route.transferIndex(target)[key] != number) return direct
        var best = direct
        var newest = journal.savedAt(id, routeId, number)
        for (otherId in aliases(id)) {
            val original = watchedEntries[otherId]
            val movie = original?.movie ?: getMovie(otherId) ?: continue
            val rec = recordById[otherId]
            val sourceRoutes = original?.routes ?: getPlaybackRoutes(otherId)
            for (otherRoute in sourceRoutes) {
                val offset = otherRoute.transferIndex(movie)[key] ?: continue
                val progress = journal.read(otherId, otherRoute.id, offset)
                val isHead = rec != null && rec.episode == offset &&
                    (rec.routeId == otherRoute.id || rec.routeId == null && otherRoute === sourceRoutes.firstOrNull())
                val time = if (isHead) rec!!.watchedAt else journal.savedAt(otherId, otherRoute.id, offset)
                if (best != null && time <= newest) continue
                val value = if (isHead && rec!!.durationMillis > 0 && rec.positionMillis > 0)
                    EpisodeProgress(rec.positionMillis, rec.durationMillis) else progress
                if (value != null) {
                    best = value
                    newest = time
                }
            }
        }
        return best
    }

    internal fun highestEpisodes(): Map<String, Int> {
        val highs = journal.highestEpisodes().toMutableMap()
        for (movie in favorites) {
            val routes = getPlaybackRoutes(movie.id)
            val route = routes.firstOrNull() ?: continue
            highs[movie.id] = route.episodes.maxOfOrNull {
                if (episodeProgress(movie.id, route.id, it.number) != null) it.publishedIndex() else 0
            } ?: 0
        }
        return highs
    }

    val sources: List<TvBoxSource> get() = sourceState.value
    val selectedSourceId: String get() = selectedState.value
    val sourceRevision: Int get() = revisionState.intValue
    val fallbackMovie: Movie? get() = local.getMovies(Catalog.FirstPage, categories.first()).items.firstOrNull()

    /** 输入：独立片源配置；输出：真实接口检测结果，不更改当前选择、片单或观看记录。 */
    private val sourceResponses = ConcurrentHashMap<String, SourceCheckResult>()

    override suspend fun checkSource(source: TvBoxSource): SourceCheckResult =
        SourceAvailabilityProbe.check(source).also { result ->
            cacheIfActive(source) { sourceResponses[source.id] = result }
        }

    internal fun preferredSources(candidates: List<TvBoxSource>): List<TvBoxSource> =
        prioritizeSources(candidates, history.toList(), sourceResponses.toMap(), System.currentTimeMillis())

    internal fun latencyForMovieId(movieId: String): Long? {
        val ownerId = ownerSourceId(movieId) ?: return null
        return sourceResponses[ownerId]?.takeIf { it.status == SourceAvailability.AVAILABLE }?.latencyMillis
    }

    internal fun recommendationQueries(current: String, batch: Int): List<SupplementQuery> =
        companionQueries(current, sources, history.toList(), sourceResponses.toMap(), batch, System.currentTimeMillis())

    init {
        WebViewMediaSniffer.init(appContext)
        reloadFromPreferences(bumpRevision = false)
    }

    // 所有写入在仓库锁内；命中页会改变访问顺序，因此读取也需要同步。
    private fun <K, V> recentPages(limit: Int): MutableMap<K, V> =
        object : LinkedHashMap<K, V>(limit, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>?) = size > limit
        }

    /** 只在片单和跨站搜索落定后回收；保留所有能从界面、页缓存或持久化记录打开的线路。 */
    @Synchronized
    internal fun compactCatalog(pressure: Boolean, visibleIds: () -> HashSet<String>) {
        if (activeLookups != 0 || (!pressure && library.size < nextSweepSize)) return
        if (pressure) {
            pages.clear()
            catalogPages.clear()
            playlists.clear()
        }
        val keep = visibleIds()
        records.mapTo(keep) { it.movieId }
        favoriteEntries.value.mapTo(keep) { it.movie.id }
        keep.addAll(alternateIds)
        pages.values.forEach { page -> page.items.mapTo(keep) { it.id } }
        catalogPages.values.forEach { page -> page.items.mapTo(keep) { it.id } }
        playlists.values.forEach { list -> list.mapTo(keep) { it.id } }
        library.keys.retainAll(keep)
        xbpqDetails.keys.retainAll(keep)
        nextSweepSize = library.size + 256
    }

    private inline fun <T> duringLookup(block: () -> T): T {
        synchronized(this) { activeLookups++ }
        try { return block() } finally { synchronized(this) { activeLookups-- } }
    }

    /** 备份恢复后无需重启，热重载片源、观看历史与收藏列表并刷新界面。 */
    @Synchronized
    fun reloadFromPreferences(bumpRevision: Boolean = true) {
        historyEpoch++
        if (bumpRevision) local.reload()
        deletedSourceKeys.clear()
        deletedSourceKeys.addAll(preferences.getStringSet("deletedSourceKeys", emptySet()).orEmpty())
        library.clear()
        watchedEntries.clear()
        sourceResponses.clear()
        alternateIds.clear()
        nextSweepSize = 512
        pages.clear()
        playlists.clear()
        types.clear()
        cmsCatalogs.clear()
        xbpqRules.clear()
        xbpqCatalogs.clear()
        xbpqDetails.clear()
        observedCatalogs.clear()
        catalogPages.clear()
        val defaults = defaultFeed.cached()?.let(::readSources)?.takeIf { it.isNotEmpty() } ?: bundledSites
        val imports = runCatching { readSources(JSONArray(preferences.getString("importedSources", "[]"))) }.getOrDefault(emptyList())
        val combined = mergeDefaultSites(defaults, imports, deletedSourceKeys)
        val nextSources = combined + TvBoxSource("local", "本地 / 直链", "")
        val nextSelected = preferences.getString("source", null)?.takeIf { saved -> nextSources.any { it.id == saved } }
            ?: nextSources.first().id
        val loadedRecords = mutableListOf<WatchHistory>()
        for (entry in readEntries("watchedMovies")) {
            library[entry.movie.id] = entry
            watchedEntries[entry.movie.id] = entry
        }
        val nextFavorites = readEntries(FAVORITE_MOVIES)
        nextFavorites.forEach { library.putIfAbsent(it.movie.id, it) }
        val rows = legacyRows("history")
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i)
            val rec = runCatching {
                requireNotNull(row)
                val id = row.getString("movieId")
                require(id.isNotBlank() && getMovie(id) != null)
                WatchHistory(id, row.getInt("episode"), row.getLong("position"), row.getLong("duration"),
                    row.getLong("watchedAt"), row.optString("routeId").ifBlank { null })
            }.getOrNull()
            if (rec == null) {
                preserveUnreadable("history")
                continue
            }
            loadedRecords.add(rec)
            library[rec.movieId]?.let { watchedEntries.putIfAbsent(rec.movieId, it) }
        }
        persistedHead = loadedRecords.firstOrNull()
        persistedEntry = persistedHead?.let { watchedEntries[it.movieId] }
        persistedHead?.let { head ->
            // 只覆盖对应快照的第一条，旧进度不能复活已删除记录，也不能串到其他影片。
            if (progress.getString("movieId", null) == head.movieId &&
                progress.getLong("base", -1L) == head.watchedAt) {
                loadedRecords[0] = head.copy(
                    episode = progress.getInt("episode", head.episode),
                    routeId = progress.getString("route", null),
                    positionMillis = progress.getLong("position", head.positionMillis),
                    durationMillis = progress.getLong("duration", head.durationMillis),
                    watchedAt = progress.getLong("at", head.watchedAt),
                )
            }
        }
        loadedRecords.addAll(local.history.filter { old -> loadedRecords.none { it.movieId == old.movieId } })
        nextFavorites.forEach { entry ->
            if (local.getMovie(entry.movie.id) == null) {
                val saved = library[entry.movie.id]
                if (saved == null || hasNewMainEpisode(saved.movie, saved.routes, entry.movie, entry.routes) ||
                    sameSeriesWithNewEpisodes(saved.movie, entry.movie)) library[entry.movie.id] = entry
            }
        }
        Snapshot.withMutableSnapshot {
            sourceState.value = nextSources
            selectedState.value = nextSelected
            records.clear()
            records.addAll(loadedRecords)
            favoriteEntries.value = nextFavorites
            rebuildIndex()
            newEpisodes = preferences.getStringSet("series-updates", emptySet()).orEmpty()
                .intersect(nextFavorites.map { it.movie.id }.toSet())
            if (bumpRevision) revisionState.intValue++
        }
    }

    // Never silently overwrite a damaged legacy array when the next valid record is saved.
    private fun preserveUnreadable(key: String) {
        val backup = "unreadable-v1-$key"
        if (preferences.contains(backup)) return
        val raw = preferences.getString(key, null) ?: return
        preferences.edit().putString(backup, raw).apply()
    }

    private fun legacyRows(key: String): JSONArray =
        runCatching { JSONArray(preferences.getString(key, "[]")) }
            .getOrElse { preserveUnreadable(key); JSONArray() }

    private fun readEntries(key: String): List<Entry> {
        val rows = legacyRows(key)
        return (0 until rows.length()).mapNotNull { index ->
            runCatching {
                val row = rows.getJSONObject(index)
                val slots = row.optJSONObject("savedSlots")
                val routes = SourceImport.readRoutes(row).map { line ->
                    val indices = slots?.optJSONArray(line.id) ?: return@map line
                    val numbers = (0 until indices.length()).map { indices.optInt(it) }
                    if (numbers.size != line.episodes.size || numbers.any { it <= 0 } ||
                        numbers.distinct().size != numbers.size) return@map line
                    line.copy(episodes = line.episodes.mapIndexed { i, track -> track.copy(number = numbers[i]) })
                }
                require(row.getString("id").isNotBlank() && row.getString("title").isNotBlank() && routes.isNotEmpty())
                Entry(readMovie(row, routes), routes)
            }.getOrElse { preserveUnreadable(key); null }
        }.distinctBy { it.movie.id }
    }

    fun isFavorite(movieId: String): Boolean = favoriteId(movieId) != null

    /** Keeps a playable copy of a favorite independently of source and watch history. */
    @Synchronized
    fun setFavorite(movie: Movie, favorite: Boolean): Boolean {
        if (movie.id.isDeviceMovieId()) return false
        val current = favoriteEntries.value
        if (isFavorite(movie.id) == favorite) return true

        val updated = if (favorite) {
            val routes = getPlaybackRoutes(movie.id).filter { it.episodes.isNotEmpty() }
            if (movie.id.isBlank() || movie.title.isBlank() || routes.isEmpty()) return false
            listOf(Entry(movie, routes)) + current
        } else {
            val ids = aliases(movie.id)
            current.filterNot { it.movie.id in ids }
        }
        storeFavorites(updated, newEpisodes - aliases(movie.id))
        return true
    }

    @Synchronized
    internal fun removeFavoriteWithUndo(movie: Movie): () -> Unit {
        val ids = aliases(movie.id)
        val removed = favoriteEntries.value.withIndex().filter { it.value.movie.id in ids }
        val badges = newEpisodes.intersect(ids)
        val epoch = historyEpoch
        setFavorite(movie, false)
        return {
            synchronized(this) {
                if (epoch == historyEpoch && !isFavorite(movie.id)) {
                    val merged = favoriteEntries.value.toMutableList()
                    for ((position, entry) in removed) {
                        library.putIfAbsent(entry.movie.id, entry)
                        merged.add(position.coerceAtMost(merged.size), entry)
                    }
                    storeFavorites(merged, newEpisodes + badges)
                }
            }
        }
    }

    private fun storeFavorites(updated: List<Entry>, badges: Set<String>) {
        val rows = JSONArray().apply { updated.forEach { put(writeMovie(it)) } }
        preferences.edit().putString(FAVORITE_MOVIES, rows.toString())
            .putStringSet("series-updates", badges).apply()
        Snapshot.withMutableSnapshot {
            favoriteEntries.value = updated
            rebuildIndex()
            newEpisodes = badges
        }
    }

    internal suspend fun refreshFavorites(automatic: Boolean): FavoriteCheck? {
        if (checkingFavorites || favorites.isEmpty()) return null
        checkingFavorites = true
        try {
            val result = checkSeries(sources, favoriteEntries.value.map { it.movie }, automatic, appContext, ::applySeriesUpdate)
            favoriteCheckMessage = result.message
            return result
        } finally {
            checkingFavorites = false
        }
    }

    @Synchronized
    private fun applySeriesUpdate(source: TvBoxSource, old: Movie, row: JSONObject): Boolean {
        val before = favoriteEntries.value
        val index = before.indexOfFirst { it.movie === old }
        if (index < 0 || sources.none { it === source }) return false
        val routes = SourceImport.readRoutes(row).ifEmpty { return false }
        val fresh = readMovie(row, routes)
        if (!hasNewMainEpisode(old, before[index].routes, fresh, routes)) return false
        val updated = Entry(fresh, routes)
        storeFavorites(before.toMutableList().apply { set(index, updated) }, newEpisodes + old.id)
        library[old.id] = updated
        return true
    }

    private fun readSources(array: JSONArray): List<TvBoxSource> = (0 until array.length()).mapNotNull { i ->
        val row = array.optJSONObject(i) ?: return@mapNotNull null
        val type = row.optInt("type", 1)
        val api = row.optString("api")
        val format = row.optString("format", "cms")
        val validXbpq = type == 3 && format == "xbpq" && (SourceImport.validUrl(api) || api.trimStart().startsWith("{"))
        val validDirect = type in listOf(0, 1) && SourceImport.validUrl(api)
        if (!validDirect && !validXbpq) null else TvBoxSource(
            row.optString("key").ifBlank { "import:" + SourceImport.hash(SourceImport.sourceKey(api)) },
            SourceImport.clean(row.optString("name")).ifBlank {
                runCatching { Uri.parse(api).host.orEmpty() }.getOrDefault("").ifBlank { "网页规则源" }
            },
            api, type,
            row.optString("config", row.optString("origin")), format,
            playbackHeaders = SourceImport.declaredPlaybackHeaders(row),
            playbackResolver = SourceImport.readPlaybackResolver(row.optJSONObject("playbackResolver")),
            playbackResolversByFlag = SourceImport.readFlagResolvers(row.optJSONObject("playbackResolversByFlag")),
        )
    }.distinctBy { SourceImport.sourceKey(it.api) }

    @Synchronized
    fun selectSource(id: String) {
        if (sources.none { it.id == id }) return
        Snapshot.withMutableSnapshot { selectedState.value = id }
        preferences.edit().putString("source", id).apply()
    }

    /** 删除站点配置并记住内置站的删除状态；历史和播放地址独立保留。 */
    @Synchronized
    fun deleteSource(id: String): Boolean = removeNetworkSources { it.id == id } > 0

    @Synchronized
    fun clearNetworkSources(): Int {
        defaultFeed.auto(false)
        return removeNetworkSources { true }
    }

    internal suspend fun refreshDefaultSites(force: Boolean = true): String =
        defaultFeed.refresh(force, bundledSites, ::publishDefaultSites)

    // Reconcile against the latest local state, including deletions/imports made during download.
    // Reuse unchanged objects so ongoing page and playback requests retain their identity.
    @Synchronized
    private fun publishDefaultSites(rows: JSONArray): String {
        val latest = readSources(rows)
        require(latest.isNotEmpty() && latest.size == rows.length())
        val before = sources.associateBy { it.id }
        val next = mergeDefaultSites(latest, sources.filter { it.id.startsWith("import:") }, deletedSourceKeys)
            .map { site -> before[site.id]?.takeIf { it == site } ?: site } + before.getValue("local")
        if (next == sources) return "小盒清单已是最新，上游共 ${latest.size} 个"
        val selected = selectedSourceId.takeIf { id -> next.any { it.id == id } } ?: next.first().id
        val active = next.associateBy { it.id }
        val obsolete = before.keys.filterTo(hashSetOf()) { before[it] !== active[it] }
        invalidateSourceCaches(obsolete)
        val changedSelection = selected != selectedSourceId
        if (changedSelection) preferences.edit().putString("source", selected).apply()
        Snapshot.withMutableSnapshot {
            sourceState.value = next
            selectedState.value = selected
            revisionState.intValue++
        }
        val added = active.keys.count { it !in before }
        val removed = before.keys.count { it !in active }
        return "小盒已更新，新增 $added 个，移除 $removed 个，调整 ${obsolete.size - removed} 个"
    }

    private fun removeNetworkSources(matches: (TvBoxSource) -> Boolean): Int {
        val (removed, remaining) = sources.partition { it.id != "local" && matches(it) }
        if (removed.isEmpty()) return 0

        val removedIds = removed.mapTo(hashSetOf()) { it.id }
        val selected = if (selectedSourceId in removedIds) remaining.first().id else selectedSourceId
        deletedSourceKeys += removed.map { SourceImport.sourceKey(it.api) }
        persistSources(remaining, selected)
        invalidateSourceCaches(removedIds)
        Snapshot.withMutableSnapshot {
            sourceState.value = remaining
            selectedState.value = selected
            revisionState.intValue++
        }
        return removed.size
    }

    private fun invalidateSourceCaches(removedIds: Set<String>) {
        val prefixes = removedIds.map { "$it|" }
        pages.keys.removeAll { key -> prefixes.any { key.startsWith(it) } }
        catalogPages.keys.removeAll { it.sourceId in removedIds }
        removedIds.forEach { id ->
            sourceResponses.remove(id)
            playlists.remove(id)
            types.remove(id)
            cmsCatalogs.remove(id)
            xbpqRules.remove(id)
            xbpqCatalogs.remove(id)
            observedCatalogs.remove(id)
        }
        xbpqDetails.entries.removeAll { it.value.source.id in removedIds }
    }

    private fun persistSources(updated: List<TvBoxSource>, selected: String) {
        val sourceJson = JSONArray()
        updated.filter { it.id.startsWith("import:") }.forEach { source ->
            sourceJson.put(JSONObject().put("key", source.id).put("name", source.name).put("api", source.api)
                .put("type", source.type).put("origin", source.origin).put("format", source.format).apply {
                    if (source.playbackHeaders.isNotEmpty()) put("playbackHeaders", JSONObject(source.playbackHeaders))
                    source.playbackResolver?.let { put("playbackResolver", SourceImport.playbackResolverJson(it)) }
                    if (source.playbackResolversByFlag.isNotEmpty()) put("playbackResolversByFlag", JSONObject().apply {
                        source.playbackResolversByFlag.forEach { (flag, resolver) -> put(flag, SourceImport.playbackResolverJson(resolver)) }
                    })
                })
        }
        preferences.edit().putString("importedSources", sourceJson.toString())
            .putStringSet("deletedSourceKeys", deletedSourceKeys.toSet()).putString("source", selected).apply()
    }

    /** 持有原始配置对象的旧请求不得给已删除、或删除后重新导入的站点回填缓存。 */
    private inline fun cacheIfActive(source: TvBoxSource, publish: () -> Unit) = synchronized(this) {
        if (sources.any { it === source }) publish()
    }

    /** 输入订阅 URL 或本地文本；输出成功与跳过数量，先完成解析再原子发布新增片源。 */
    fun importSources(text: String, origin: String = ""): SourceImportResult {
        val batch = try { SourceImport.parse(text, origin) } catch (error: Exception) {
            return SourceImportResult(0, 0, 0, error.message ?: "无法识别导入内容")
        }
        return importParsed(batch)
    }

    internal fun importParsed(batch: SourceImportBatch): SourceImportResult {
        synchronized(this) {
            val updated = sources.filter { it.id != "local" }.toMutableList()
            val keys = updated.map { SourceImport.sourceKey(it.api) }.toHashSet()
            val ids = updated.map { it.id }.toHashSet()
            var addedSources = 0
            var duplicateSources = 0
            var overLimitSources = 0
            var skipped = batch.skipped
            for (source in batch.sources) {
                if (updated.size >= SourceImport.MAX_SOURCES) {
                    overLimitSources++
                    skipped++
                    continue
                }
                if (!keys.add(SourceImport.sourceKey(source.api))) {
                    duplicateSources++
                    skipped++
                    continue
                }
                val safe = if (ids.add(source.id)) source else source.copy(id = "import:" + SourceImport.hash(SourceImport.sourceKey(source.api)))
                ids.add(safe.id)
                updated += safe
                deletedSourceKeys.remove(SourceImport.sourceKey(safe.api))
                addedSources++
            }
            val (addedMovies, duplicateMovies) = local.importMovies(batch.movies)
            skipped += duplicateMovies
            if (addedSources > 0 || addedMovies > 0) {
                Snapshot.withMutableSnapshot {
                    sourceState.value = updated + TvBoxSource("local", "本地 / 直链", "")
                    if (addedSources == 0 && addedMovies > 0) selectedState.value = "local"
                    revisionState.intValue++
                }
                persistSources(updated, selectedSourceId)
                pages.clear()
                catalogPages.clear()
            }
            val details = buildList {
                if (duplicateSources > 0) add("已存在 $duplicateSources 个片源")
                if (overLimitSources > 0) add("$overLimitSources 个超出上限")
                if (batch.skippedPluginSites > 0) add("${batch.skippedPluginSites} 个站点需 TVBox 插件（JAR/JS/嗅探）暂不支持")
                addAll(batch.notes.filter { it.isNotBlank() })
            }.distinct().take(3)
            val message = when {
                addedSources == 0 && addedMovies == 0 && duplicateSources > 0 -> {
                    val tail = details.filterNot { it.startsWith("已存在") }.joinToString("；")
                    if (tail.isBlank()) "该订阅中的 $duplicateSources 个兼容片源均已在列表中"
                    else "该订阅中的 $duplicateSources 个兼容片源均已在列表中；$tail"
                }
                else -> {
                    val tail = if (details.isEmpty()) "" else "（${details.joinToString("，")}）"
                    "新增 $addedSources 个片源、$addedMovies 条媒体，跳过 $skipped 条$tail"
                }
            }
            return SourceImportResult(addedSources, addedMovies, skipped, message)
        }
    }

    override fun getMovies(page: Int, category: String, query: String): MoviePage = duringLookup {
        val source = sources.firstOrNull { it.id == selectedSourceId } ?: sources.last()
        if (source.id == "local") return local.getMovies(page, category, query)
        val key = "${source.id}|$category|${query.trim()}|$page"
        synchronized(this) { pages[key] }?.let { return it }
        if (source.format == "m3u") return playlistPage(source, page, category, query).also { chunk -> cacheIfActive(source) { pages[key] = chunk } }
        if (source.format == "xbpq") {
            return xbpqLegacyPage(source, page, category, query.trim()).also { chunk ->
                cacheIfActive(source) {
                    pages[key] = chunk
                }
            }
        }
        if (category != categories.first() && !types.containsKey(source.id)) {
            rememberTypes(source, SourceImport.cmsDocument(SourceImport.download(cmsRequestUrl(source.api, "list"))))
        }
        return fetch(source, page, category, query.trim()).also { chunk ->
            cacheIfActive(source) {
                pages[key] = chunk
            }
        }
    }

    internal fun getSourceCatalog(sourceId: String): SourceCatalog = duringLookup {
        val source = catalogSource(sourceId)
        return when {
            source.id == "local" -> local.getSourceCatalog()
            source.format == "m3u" -> buildLocalCatalog(playlistMovies(source))
            source.format == "xbpq" -> xbpqCatalog(source)
            else -> cmsCatalog(source).directory
        }
    }

    internal fun getCatalogMovies(
        sourceId: String,
        page: Int,
        channelId: String,
        query: String,
        filters: Map<String, String>,
        refresh: Boolean = false,
    ): MoviePage = duringLookup {
        val source = catalogSource(sourceId)
        if (source.id == "local") return local.getCatalogMovies(page, channelId, query, filters)
        if (source.format == "m3u") return localCatalogPage(playlistMovies(source, refresh), page, channelId, query, filters)
        if (source.format == "xbpq") {
            val cateId = channelId.removePrefix("xbpq:").takeIf { channelId.startsWith("xbpq:") }
            val key = CatalogPageKey(sourceId, page, cateId, query.trim(), emptyMap())
            if (!refresh) synchronized(this) { catalogPages[key] }?.let { return it }
            val remote = xbpqCatalogPage(source, page, cateId, key.query)
            val merged = if (page == Catalog.FirstPage && key.query.isNotBlank()) {
                mergeCachedSourceSearchHits(remote, sourceId, key.query)
            } else remote
            return merged.also { chunk ->
                cacheCatalogPage(source, key, chunk, refresh)
            }
        }

        val directory = if (channelId == CatalogRecommend) null else cmsCatalog(source)
        val facets = directory?.directory?.facets(channelId, filters).orEmpty()
        val subtype = facets.firstOrNull { it.key == CatalogSubtype }
        val type = filters[CatalogSubtype]?.takeIf { value -> subtype?.options?.any { it.value == value } == true }
            ?: directory?.typeByChannel?.get(channelId)
        if (channelId != CatalogRecommend && type == null) return MoviePage(emptyList(), false)
        val nativeFilters = facets.filter { it.key != CatalogSubtype }.mapNotNull { facet ->
            val value = filters[facet.key]?.takeIf { value -> facet.options.any { it.value == value } }
            value?.let { facet.key to it }
        }.toMap()
        val key = CatalogPageKey(sourceId, page, type, query.trim(), nativeFilters)
        if (!refresh) synchronized(this) { catalogPages[key] }?.let { return it }
        val categoryResolver: (JSONObject) -> String = { row ->
            SourceImport.clean(row.optString("type_name")).ifBlank {
                directory?.directory?.channels?.firstOrNull { it.id == channelId }?.label ?: "未分类"
            }
        }
        var result = fetchType(source, page, type, key.query, nativeFilters, categoryResolver)
        if (page == Catalog.FirstPage && key.query.isNotBlank()) {
            // 外文人名含空格或间隔号（·/・）导致部分 CMS `wd=` 返回 0 结果时，尝试规范化/姓氏兜底检索并严格校验匹配。
            if (result.items.isEmpty() && type == null && nativeFilters.isEmpty()) {
                for (fallbackQuery in personFallbackSearchQueries(key.query)) {
                    val candidate = runCatching {
                        fetchType(source, page, null, fallbackQuery, emptyMap(), categoryResolver)
                    }.getOrNull() ?: continue
                    val verified = candidate.items.filter { it.matchesSearchKeyword(key.query) || it.matchesSearchKeyword(fallbackQuery) }
                    if (verified.isNotEmpty()) {
                        result = MoviePage(verified, false)
                        break
                    }
                }
            }
            result = mergeCachedSourceSearchHits(result, sourceId, key.query)
        }
        return result.also { chunk -> cacheCatalogPage(source, key, chunk, refresh) }
    }

    private fun ownerSourceId(movieId: String): String? = when {
        movieId.startsWith("tvbox:") -> movieId.substringAfter("tvbox:").substringBefore(':').takeIf { it.isNotBlank() }
        movieId.startsWith("xbpq:") -> movieId.substringAfter("xbpq:").substringBefore(':').takeIf { it.isNotBlank() }
        else -> "local"
    }

    /** 合并同片源已缓存片库中通过导演、主演或片名命中的作品，弥补仅索引片名的 CMS 站点短板。 */
    private fun mergeCachedSourceSearchHits(remote: MoviePage, sourceId: String, query: String): MoviePage {
        val cached = searchCachedForSource(sourceId, query)
        if (cached.isEmpty()) return remote
        val seenIds = remote.items.mapTo(HashSet(remote.items.size + cached.size)) { it.id }
        val seenTitles = remote.items.mapTo(HashSet(remote.items.size + cached.size)) { it.recommendationTitleKey() }
        val extras = cached.filter { movie ->
            seenIds.add(movie.id) && seenTitles.add(movie.recommendationTitleKey())
        }
        if (extras.isEmpty()) return remote
        return remote.copy(items = remote.items + extras)
    }

    internal fun searchCachedForSource(sourceId: String, query: String): List<Movie> {
        val keyword = query.trim()
        if (keyword.isEmpty()) return emptyList()
        val collected = LinkedHashMap<String, Movie>()
        fun accept(movie: Movie) {
            if (ownerSourceId(movie.id) == sourceId && movie.matchesSearchKeyword(keyword)) {
                collected.putIfAbsent(movie.id, movie)
            }
        }
        favoriteEntries.value.forEach { accept(it.movie) }
        library.values.forEach { accept(it.movie) }
        synchronized(this) {
            catalogPages.values.forEach { page -> page.items.forEach(::accept) }
            pages.values.forEach { page -> page.items.forEach(::accept) }
            playlists.values.forEach { list -> list.forEach(::accept) }
        }
        return collected.values.sortedBy { it.searchMatchRank(keyword) }
    }

    /** 在全部已缓存片库、收藏与历史中按片名/导演/主演即时检索，并准确归属到真实片源。 */
    internal fun searchCachedMatchesAcrossSources(
        query: String,
        excludeSourceId: String? = null,
    ): List<Pair<TvBoxSource, Movie>> {
        val keyword = query.trim()
        if (keyword.isEmpty()) return emptyList()
        val sourceMap = sources.associateBy { it.id }
        val collected = LinkedHashMap<String, Pair<TvBoxSource, Movie>>()
        fun accept(movie: Movie) {
            val ownerId = ownerSourceId(movie.id) ?: return
            if (excludeSourceId != null && ownerId == excludeSourceId) return
            val owner = sourceMap[ownerId] ?: return
            if (movie.matchesSearchKeyword(keyword)) {
                collected.putIfAbsent(movie.id, owner to movie)
            }
        }
        favoriteEntries.value.forEach { accept(it.movie) }
        library.values.forEach { accept(it.movie) }
        synchronized(this) {
            catalogPages.values.forEach { page -> page.items.forEach(::accept) }
            pages.values.forEach { page -> page.items.forEach(::accept) }
            playlists.values.forEach { list -> list.forEach(::accept) }
        }
        return collected.values.sortedBy { it.second.searchMatchRank(keyword) }
    }

    private fun cacheCatalogPage(source: TvBoxSource, key: CatalogPageKey, chunk: MoviePage, refresh: Boolean) {
        cacheIfActive(source) {
            // 刷新成功后才淘汰同一筛选条件的旧分页，失败仍可浏览原来的片单。
            if (refresh) catalogPages.keys.removeAll {
                it.sourceId == key.sourceId && it.type == key.type && it.query == key.query && it.filters == key.filters
            }
            catalogPages[key] = chunk
        }
    }

    private fun catalogSource(sourceId: String): TvBoxSource =
        sources.firstOrNull { it.id == sourceId } ?: error("片源已移除")

    private fun cmsCatalog(source: TvBoxSource): CmsSourceCatalog {
        cmsCatalogs[source.id]?.let { return it }
        val observed = observedCatalogs[source.id]
        val document = try {
            SourceImport.cmsDocument(SourceImport.download(cmsRequestUrl(source.api, "list")))
        } catch (error: Exception) {
            if (error is CancellationException || error is InterruptedException || Thread.currentThread().isInterrupted ||
                observed?.categories.isNullOrEmpty()) throw error
            null
        }
        if (document != null) rememberTypes(source, document)
        val categories = document?.categories.orEmpty().ifEmpty {
            (observed?.categories.orEmpty() + document?.observedCategories().orEmpty()).distinctBy { it.id }
        }
        val nativeFacets = observed?.facets.orEmpty() + document?.nativeFacets.orEmpty()
        return buildCmsSourceCatalog(categories, nativeFacets).also { catalog ->
            cacheIfActive(source) { cmsCatalogs[source.id] = catalog }
        }
    }

    private fun rememberTypes(source: TvBoxSource, root: SourceCmsDocument) {
        if (root.classes.isEmpty()) return
        val candidates = mapOf("电影" to listOf("电影", "电影片"), "剧集" to listOf("电视剧", "连续剧", "剧集"), "动漫" to listOf("动漫", "动漫片", "动画片"))
        val mapped = candidates.mapNotNull { (categoryName, options) ->
            options.firstNotNullOfOrNull { root.classes[it] }?.let { categoryName to it }
        }.toMap()
        cacheIfActive(source) { types[source.id] = mapped }
    }

    private fun fetch(source: TvBoxSource, page: Int, category: String, query: String): MoviePage {
        val type = if (category == categories.first()) null else (types[source.id]?.get(category) ?: error("该片源未提供此分类，请切换推荐或片源"))
        return fetchType(source, page, type, query, emptyMap()) { row ->
            if (category == categories.first()) inferCategory(row.optString("type_name")) else category
        }
    }

    private fun fetchType(
        source: TvBoxSource,
        page: Int,
        type: String?,
        query: String,
        filters: Map<String, String>,
        category: (JSONObject) -> String,
    ): MoviePage {
        val root = SourceImport.cmsDocument(SourceImport.download(cmsRequestUrl(source.api, "detail", page, query, type, filters)))
        rememberTypes(source, root)
        if (type == null && query.isBlank() && page == Catalog.FirstPage) {
            val found = root.categories.ifEmpty { root.observedCategories() }
            if (found.isNotEmpty()) cacheIfActive(source) {
                observedCatalogs[source.id] = ObservedCatalog(found, root.nativeFacets)
            }
        }
        val movies = root.rows.mapNotNull { row ->
            val title = SourceImport.clean(row.optString("vod_name"))
            if (title.isBlank()) return@mapNotNull null
            val id = "tvbox:${source.id}:${row.optString("vod_id").ifBlank { title }}"
            val normalized = SourceImport.normalizeMovie(row, id, category(row), "片源：${source.name}", source) ?: return@mapNotNull null
            rememberMovie(normalized, source)
        }
        val hasMore = root.pageCount?.let { page + 1 < it } ?: root.rows.isNotEmpty()
        return MoviePage(movies, hasMore)
    }

    private fun inferCategory(type: String): String = when {
        type.contains("动漫") || type.contains("动画") -> "动漫"
        type.contains("剧") || type.contains("连续") -> "剧集"
        else -> "电影"
    }

    private fun playlistMovies(source: TvBoxSource, refresh: Boolean = false): List<Movie> =
        (if (refresh) null else synchronized(this) { playlists[source.id] }) ?: SourceImport.playlistRows(
            SourceImport.download(source.api, source.playbackHeaders["User-Agent"]), source.api, source.playbackHeaders,
        ).first.mapNotNull { row ->
            row.put("id", "tvbox:${source.id}:${SourceImport.hash(row.getJSONArray("episodes").getJSONObject(0).getString("url"))}")
                .put("status", "直播").put("credit", "公开直播目录：${source.name}")
            rememberMovie(row, source)
        }.also { movies -> cacheIfActive(source) { playlists[source.id] = movies } }
    private fun playlistPage(source: TvBoxSource, page: Int, category: String, query: String): MoviePage {
        val matches = playlistMovies(source).filter {
            (category == categories.first() || category == "电影") && it.matchesSearchKeyword(query)
        }
        val start = page.coerceAtLeast(0) * Catalog.PageSize
        return MoviePage(matches.drop(start).take(Catalog.PageSize), start + Catalog.PageSize < matches.size)
    }

    private fun rememberMovie(row: JSONObject, source: TvBoxSource): Movie? {
        val routes = SourceImport.readRoutes(row)
        if (routes.isEmpty()) return null
        val movie = readMovie(row, routes)
        cacheIfActive(source) { library[movie.id] = Entry(movie, routes) }
        return movie
    }

    private fun xbpqRule(source: TvBoxSource): XbpqRule {
        xbpqRules[source.id]?.let { return it }
        val rawJson = if (source.api.trimStart().startsWith("{")) {
            source.api
        } else {
            val ua = source.playbackHeaders["User-Agent"].orEmpty().ifBlank { "okhttp/3.15" }
            SourceImport.download(source.api, ua)
        }
        val parsed = XbpqRuleEngine.parseRule(rawJson) ?: error("该 XBPQ 规则文件无效，请检查片源")
        cacheIfActive(source) { xbpqRules[source.id] = parsed }
        return parsed
    }

    private fun xbpqCatalog(source: TvBoxSource): SourceCatalog {
        xbpqCatalogs[source.id]?.let { return it }
        val rule = xbpqRule(source)
        val channels = listOf(CatalogChannel(CatalogRecommend, CatalogRecommend)) +
            rule.categories.map { CatalogChannel("xbpq:${it.id}", it.name) }
        return SourceCatalog(channels).also { cat -> cacheIfActive(source) { xbpqCatalogs[source.id] = cat } }
    }

    private fun xbpqLegacyPage(source: TvBoxSource, page: Int, category: String, query: String): MoviePage {
        val rule = xbpqRule(source)
        val cateId = if (category == categories.first()) null else {
            rule.categories.firstOrNull { it.name.contains(category) || category.contains(it.name) }?.id
        }
        return xbpqCatalogPage(source, page, cateId, query)
    }

    private fun xbpqCatalogPage(source: TvBoxSource, page: Int, categoryId: String?, query: String): MoviePage {
        val rule = xbpqRule(source)
        val pageOne = page.coerceAtLeast(0) + 1
        val isSearch = query.isNotBlank()
        val url = if (isSearch) {
            XbpqRuleEngine.buildSearchUrl(rule, query, pageOne) ?: return MoviePage(emptyList(), false)
        } else {
            XbpqRuleEngine.buildCategoryUrl(rule, categoryId, pageOne)
        }
        val html = SourceImport.downloadWithHeaders(url, rule.headers)
        val items = XbpqRuleEngine.parseListPage(rule, html, url, isSearch = isSearch)
        val categoryLabel = rule.categories.firstOrNull { it.id == categoryId }?.name ?: "影视"
        val movies = items.map { item ->
            val id = "xbpq:${source.id}:${SourceImport.hash(item.detailUrl)}"
            val existing = library[id]
            val movie = existing?.movie ?: Movie(
                id = id,
                title = item.title,
                category = categoryLabel,
                year = "",
                region = "",
                genres = categoryLabel,
                durationMillis = 0L,
                score = "",
                status = item.subtitle.ifBlank { "网页规则源" },
                poster = item.posterUrl,
                backdrop = item.posterUrl,
                synopsis = "",
                episodeCount = 1,
                sourceCredit = "片源：${source.name}",
            )
            cacheIfActive(source) {
                library.putIfAbsent(id, Entry(movie, existing?.routes.orEmpty()))
                xbpqDetails[id] = XbpqDetailRef(source, item.detailUrl)
            }
            movie
        }
        val hasMore = items.isNotEmpty() && (!isSearch || rule.searchUrlTemplate.contains("{pg}") || rule.searchUrlTemplate.contains("{catePg}"))
        return MoviePage(movies, hasMore)
    }

    override fun ensureMovieDetailLoaded(id: String): List<PlaybackRoute> {
        val existing = library[id]
        if (existing != null && existing.routes.isNotEmpty()) return existing.routes
        val ref = xbpqDetails[id] ?: return getPlaybackRoutes(id)
        val rule = xbpqRule(ref.source)
        val html = SourceImport.downloadWithHeaders(ref.detailUrl, rule.headers)
        val detail = XbpqRuleEngine.parseDetailPage(rule, html, ref.detailUrl)
        if (detail.routes.isEmpty()) return emptyList()
        val baseMovie = existing?.movie ?: return detail.routes
        val enriched = baseMovie.copy(
            year = detail.year.ifBlank { baseMovie.year },
            region = detail.region.ifBlank { baseMovie.region },
            genres = detail.genres.ifBlank { baseMovie.genres },
            status = detail.status.ifBlank { "共 ${detail.routes.first().episodes.size} 集" },
            episodeCount = detail.routes.first().episodes.size,
            director = detail.director,
            cast = detail.actor,
            synopsis = detail.synopsis.ifBlank { baseMovie.synopsis },
        )
        cacheIfActive(ref.source) {
            library[id] = Entry(enriched, detail.routes)
        }
        return detail.routes
    }

    // A downloaded episode can be opened before the original catalogue has been loaded.
    @Synchronized
    internal fun attachOfflineMovie(movie: Movie, routes: List<PlaybackRoute>) {
        if (movie.id.isDeviceMovieId() || getMovie(movie.id) != null) return
        val playable = routes.mapNotNull { route ->
            val items = route.episodes.filter { it.url.isNotBlank() }
            if (items.isEmpty()) null else route.copy(episodes = items)
        }
        if (playable.isNotEmpty()) library[movie.id] = Entry(movie, playable)
    }

    override fun getMovie(id: String): Movie? = library[id]?.movie ?: local.getMovie(id)
    override fun getEpisodes(id: String): List<Episode> = library[id]?.routes?.firstOrNull()?.episodes ?: local.getEpisodes(id)
    override fun getPlaybackRoutes(id: String): List<PlaybackRoute> = library[id]?.routes ?: local.getPlaybackRoutes(id)
    override fun addSource(title: String, url: String): Movie? = local.addSource(title, url)?.also {
        synchronized(this) { Snapshot.withMutableSnapshot { revisionState.intValue++ } }
    }

    fun addExternalMediaUri(title: String, uri: String): Movie? = local.addExternalMediaUri(title, uri)?.also {
        synchronized(this) { Snapshot.withMutableSnapshot { revisionState.intValue++ } }
    }

    /** 最多并发三个站点查询，同名且年份不冲突才视为候选，不更改当前片源。 */
    override suspend fun findAlternatives(movieId: String, onMatches: (List<Movie>) -> Unit): Unit = duringLookup {
        synchronized(this) { alternateIds.clear() }
        if (movieId.isDeviceMovieId()) return
        val original = getMovie(movieId) ?: return
        val title = comparableTitle(original.title)
        val work = original.workKey()
        if (title.isBlank()) return
        val yearPattern = Regex("(?:19|20)\\d{2}")
        val year = yearPattern.find(original.year)?.value.orEmpty()
        val targets = preferredSources(sources.filter {
            it.id != "local" && it.format == "cms" && !movieId.startsWith("tvbox:${it.id}:")
        }).take(8)
        if (targets.isEmpty()) return
        val slots = Semaphore(3)
        val responded = AtomicBoolean()
        withTimeoutOrNull(22_000L) {
            for (source in targets) launch {
                slots.withPermit {
                    if (sources.none { it === source }) return@withPermit
                    val started = android.os.SystemClock.elapsedRealtime()
                    fun recordResponse(status: SourceAvailability) {
                        val elapsed = android.os.SystemClock.elapsedRealtime() - started
                        cacheIfActive(source) {
                            sourceResponses[source.id] = SourceCheckResult(source.id, status, elapsed, "", System.currentTimeMillis())
                        }
                    }
                    val matches = try {
                        SourceRequests.run(timeoutMillis = 7_000L) {
                            fetch(source, 0, categories.first(), original.title).items.filter { item ->
                                val otherYear = yearPattern.find(item.year)?.value.orEmpty()
                                (item.workKey() == work || (comparableTitle(item.title) == title &&
                                    (year.isBlank() || otherYear.isBlank() || year == otherYear))) &&
                                    getEpisodes(item.id).any { it.url.isNotBlank() }
                            }.distinctBy { it.id }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        recordResponse(SourceAvailability.FAILED)
                        return@withPermit
                    }
                    ensureActive()
                    recordResponse(SourceAvailability.AVAILABLE)
                    if (sources.any { it === source }) {
                        responded.set(true)
                        if (matches.isNotEmpty()) {
                            synchronized(this@TvBoxMovieRepository) { matches.mapTo(alternateIds) { it.id } }
                            onMatches(matches)
                        }
                    }
                }
            }
        }
        if (!responded.get()) throw java.io.IOException("其他片源均未响应")
    }

    private fun comparableTitle(value: String): String = SourceImport.clean(value).lowercase().replace(Regex("[^\\p{L}\\p{N}]"), "")

    @Synchronized
    override fun saveHistory(record: WatchHistory) {
        if (record.movieId.isDeviceMovieId()) return
        val cleared = if (newEpisodes.isEmpty() || record.positionMillis <= 0L) emptySet() else
            aliases(record.movieId).intersect(newEpisodes).filterTo(hashSetOf()) { id ->
                val favorite = favoriteById[id]?.movie ?: return@filterTo false
                val matched = if (id == record.movieId) record else getMovie(record.movieId)?.let {
                    projectHistory(record, it, getPlaybackRoutes(it.id), favorite, getPlaybackRoutes(id))
                }
                val lines = favoriteById[id]?.routes ?: return@filterTo false
                val latest = lines.mapNotNull { it.seriesLine(favorite)?.latest }.maxOrNull() ?: return@filterTo false
                matched != null && lines.lineFor(matched)?.seriesLine(favorite)?.published(matched.episode) == latest
            }
        if (cleared.isNotEmpty()) {
            val remaining = newEpisodes - cleared
            preferences.edit().putStringSet("series-updates", remaining).apply()
            Snapshot.withMutableSnapshot { newEpisodes = remaining }
        }
        val previousRecord = recordById[record.movieId]
        if (previousRecord != null && (previousRecord.episode != record.episode || previousRecord.routeId != record.routeId)) {
            // A restored legacy head can be newer than its journal or have no journal entry at all.
            val oldRoute = previousRecord.routeId ?: watchedEntries[record.movieId]?.routes?.firstOrNull()?.id
            if (oldRoute != null && journal.savedAt(record.movieId, oldRoute, previousRecord.episode) < previousRecord.watchedAt) {
                journal.save(previousRecord.copy(routeId = oldRoute))
            }
        }
        journal.save(record)
        val head = persistedHead
        if (head != null && head.movieId == record.movieId && persistedEntry === library[record.movieId]) {
            val previous = records.firstOrNull()
            if (previous != null && previous.copy(watchedAt = record.watchedAt) == record) return
            Snapshot.withMutableSnapshot { records[0] = record }
            progress.edit().putString("movieId", record.movieId).putLong("base", head.watchedAt)
                .putInt("episode", record.episode).putString("route", record.routeId)
                .putLong("position", record.positionMillis).putLong("duration", record.durationMillis)
                .putLong("at", record.watchedAt).apply()
            ResumeWidgetUpdater.refreshIfActive(appContext, force = false, movieKey = "${record.movieId}:${record.episode}")
            return
        }
        library[record.movieId]?.let { watchedEntries[record.movieId] = it }
        Snapshot.withMutableSnapshot {
            records.removeAll { it.movieId == record.movieId }
            records.add(0, record)
        }
        persist()
        ResumeWidgetUpdater.refreshIfActive(appContext, force = true, movieKey = "${record.movieId}:${record.episode}")
    }
    /** 单条与批量删除共用一次持久化。只在撤销提示存活期间由调用者保留快照。 */
    @Synchronized
    internal fun removeHistoryWithUndo(requested: Set<String>): () -> Unit {
        val ids = requested.flatMapTo(hashSetOf(), ::aliases)
        val removed = records.filter { it.movieId in ids }
        val entries = removed.mapNotNull { rec -> watchedEntries.remove(rec.movieId)?.let { rec.movieId to it } }
        val progressByEpisode = journal.takeProgress(ids)
        val replayProgress = replayJournal.takeProgress(ids)
        val epoch = historyEpoch
        Snapshot.withMutableSnapshot { records.removeAll { it.movieId in ids } }
        local.deleteHistories(ids)
        persist()
        ResumeWidgetUpdater.refreshIfActive(appContext, force = true)
        var restored = false
        return {
            synchronized(this) {
                if (!restored && epoch == historyEpoch) {
                    restored = true
                    entries.forEach { (id, entry) ->
                        library.putIfAbsent(id, entry)
                        watchedEntries.putIfAbsent(id, entry)
                    }
                    journal.restoreProgress(progressByEpisode)
                    replayJournal.restoreProgress(replayProgress)
                    val merged = (records.toList() + removed).distinctBy { it.movieId }.sortedByDescending { it.watchedAt }
                    Snapshot.withMutableSnapshot {
                        records.clear()
                        records.addAll(merged)
                    }
                    persist()
                    ResumeWidgetUpdater.refreshIfActive(appContext, force = true)
                }
            }
        }
    }

    @Synchronized override fun deleteHistory(movieId: String) {
        removeHistoryWithUndo(setOf(movieId))
    }
    @Synchronized override fun clearHistory() {
        historyEpoch++
        watchedEntries.clear()
        preferences.edit().remove("unreadable-v1-history").remove("unreadable-v1-watchedMovies").apply()
        journal.remove(null)
        replayJournal.remove(null)
        Snapshot.withMutableSnapshot { records.clear() }
        local.clearHistory()
        persist()
        ResumeWidgetUpdater.refreshIfActive(appContext, force = true)
    }

    private fun persist() {
        val history = JSONArray()
        val watched = JSONArray()
        records.forEach { record ->
            history.put(JSONObject().put("movieId", record.movieId).put("episode", record.episode).put("position", record.positionMillis)
                .put("duration", record.durationMillis).put("watchedAt", record.watchedAt).put("routeId", record.routeId))
            watchedEntries[record.movieId]?.let { watched.put(writeMovie(it)) }
        }
        preferences.edit().putString("history", history.toString()).putString("watchedMovies", watched.toString()).apply()
        Snapshot.withMutableSnapshot { rebuildIndex() }
        persistedHead = records.firstOrNull()
        persistedEntry = persistedHead?.let { watchedEntries[it.movieId] }
        progress.edit().clear().apply()
    }

    private fun writeMovie(entry: Entry): JSONObject {
        val movie = entry.movie
        return JSONObject()
            .put("id", movie.id)
            .put("title", movie.title)
            .put("category", movie.category)
            .put("year", movie.year)
            .put("region", movie.region)
            .put("genres", movie.genres)
            .put("score", movie.score)
            .put("weeklyHits", movie.weeklyHits).put("dailyHits", movie.dailyHits)
            .put("updatedAtMillis", movie.updatedAtMillis)
            .put("status", movie.status)
            .put("poster", movie.poster)
            .put("backdrop", movie.backdrop)
            .put("synopsis", movie.synopsis)
            .put("director", movie.director).put("cast", movie.cast)
            .put("durationMillis", movie.durationMillis)
            .put("credit", movie.sourceCredit)
            .put("episodes", SourceImport.episodesJson(entry.routes.firstOrNull()?.episodes.orEmpty()))
            .put("routes", SourceImport.routesJson(entry.routes))
            .put("savedEpisodeCount", movie.episodeCount)
            .apply {
                // A partial download can start at 12 instead of 1.
                val slots = JSONObject()
                entry.routes.forEach { route ->
                    if (route.episodes.indices.any { route.episodes[it].number != it + 1 }) {
                        slots.put(route.id, JSONArray(route.episodes.map { it.number }))
                    }
                }
                if (slots.length() > 0) put("savedSlots", slots)
            }
    }

    private fun readMovie(row: JSONObject, routes: List<PlaybackRoute>): Movie =
        Movie(row.getString("id"), row.getString("title"), row.optString("category", "电影"),
            row.optString("year"), row.optString("region"), row.optString("genres"), row.optString("score"),
            row.optString("status"), row.optString("poster"), row.optString("backdrop", row.optString("poster")),
            row.optString("synopsis"), row.optInt("savedEpisodeCount", routes.first().episodes.size)
                .coerceAtLeast(routes.first().episodes.size), row.optLong("durationMillis", Playback.Start),
            row.optString("credit"), row.optString("director"), row.optString("cast"),
            row.optLong("weeklyHits"), row.optLong("dailyHits"), row.optLong("updatedAtMillis"))

    private companion object {
        const val FAVORITE_MOVIES = "favoriteMovies"
    }
}
