package com.moying.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items as lazyRowItems
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

internal enum class LibrarySection(val label: String, val shortLabel: String) {
    HISTORY("观看历史", "历史"),
    FAVORITES("我的收藏", "收藏"),
    OFFLINE("离线缓存", "缓存"),
}

private fun currentCalendarDayStamp(): Int =
    Calendar.getInstance().let { it.get(Calendar.YEAR) * 1000 + it.get(Calendar.DAY_OF_YEAR) }

/** 格式化片库「缓存」Tab 徽标：有活跃下载时显示 `缓存 12 · ↓2`，无下载时仅展示总数。 */
internal fun formatOfflineTabLabel(totalCount: Int, activeDownloads: Int): String = when {
    activeDownloads > 0 && totalCount > 0 -> "缓存 $totalCount · ↓$activeDownloads"
    activeDownloads > 0 -> "缓存 ↓$activeDownloads"
    totalCount > 0 -> "缓存 $totalCount"
    else -> "缓存"
}

/** 统一片库中心：顶部采用与底栏同源的液态玻璃导航滑块，并与三页 HorizontalPager 双向连续联动。 */
@Composable
internal fun HistoryScreen(
    repository: MovieRepository,
    onOpenMovie: (Movie, WatchHistory?) -> Unit,
    bottomPadding: Dp = Theme.Space.Page,
    listState: LazyGridState,
    sectionPager: PagerState,
    favoritesGridState: LazyGridState,
    offlineGridState: LazyGridState,
    returnOrder: List<String>? = null,
    offlineCache: OfflineCacheManager? = null,
    onOpenOfflineEpisode: ((movieId: String, routeId: String, episode: Int) -> Unit)? = null,
    heroState: HeroTransitionState? = null,
    switcherGlassEnabled: Boolean = true,
    switcherGlassTuning: State<GlassTuning>? = null,
    cacheGlassTuning: State<GlassTuning>? = null,
    onHistoryDeleted: ((movieId: String?) -> Unit)? = null,
    collectionsStore: LibraryCollectionsStore? = null,
    watchReport: WatchReport? = null,
    onOpenWatchReport: (() -> Unit)? = null,
    onAnnual: (() -> Unit)? = null,
    diaryCount: Int = 0,
    onOpenDiary: (() -> Unit)? = null,
    ticketCount: Int = 0,
    ticketItems: Map<String, ScreeningTicket> = emptyMap(),
    onOpenTickets: (() -> Unit)? = null,
    onManageMovieCollections: ((Movie) -> Unit)? = null,
    onEditCollection: ((CustomCollection?, onCreated: (String) -> Unit) -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    settingsAnchorModifier: Modifier = Modifier,
    onNotice: ((String) -> Unit)? = null,
    onUndoNotice: ((String, () -> Unit) -> Unit)? = null,
    downloadConcurrencyLabel: String = "",
    cacheLimitMb: Int = CacheLimitTuning.DefaultLimitMb,
    onBrowse: (() -> Unit)? = null,
    isLibraryActive: Boolean = true,
    openUpdates: Boolean = false,
    onUpdatesOpened: () -> Unit = {},
    searchGridForDock: MutableState<LazyGridState?>? = null,
) {
    val tvBox = repository as? TvBoxMovieRepository
    fun openFavorite(movie: Movie, record: WatchHistory?) {
        // If this site lacks the latest episode, keep the last confirmed playable source.
        val latest = if (record == null) tvBox?.latestFor(movie.id) else null
        val alternate = latest?.let { repository.getMovie(it.movieId) }
        val target = alternate ?: movie
        onOpenMovie(target, repository.seriesResume(target, record ?: latest))
    }
    val context = LocalContext.current
    val effectiveConcurrencyLabel = downloadConcurrencyLabel.ifBlank {
        PlaybackNetworkPreferences.readDownloadConcurrency(context).label
    }
    val offlinePanelState = offlineCache?.let { rememberOfflineCachePanelState(it) }
    var favoritesPosterWall by rememberSaveable { mutableStateOf(false) }
    var historyWall by rememberSaveable { mutableStateOf(false) }
    var statsExpanded by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val sectionNavigation = rememberScreenPagerState(sectionPager)
    val section = LibrarySection.entries[sectionPager.currentPage.coerceIn(LibrarySection.entries.indices)]
    var editing by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val selectedHistoryIds = remember { mutableStateListOf<String>() }
    fun removeHistory(records: List<WatchHistory>, message: String) {
        if (records.isEmpty()) return
        val ids = records.mapTo(linkedSetOf()) { it.movieId }
        ids.flatMap { tvBox?.aliases(it) ?: setOf(it) }.distinct().forEach { onHistoryDeleted?.invoke(it) }
        val undo: () -> Unit = if (tvBox != null) tvBox.removeHistoryWithUndo(ids) else {
            ids.forEach(repository::deleteHistory)
            val restore = {
                val current = repository.history.mapTo(hashSetOf()) { it.movieId }
                records.sortedBy { it.watchedAt }.forEach { if (it.movieId !in current) repository.saveHistory(it) }
            }
            restore
        }
        onUndoNotice?.invoke(message, undo)
    }
    var query by rememberSaveable(section) { mutableStateOf<String?>(null) }
    val searchHistory = query != null && section == LibrarySection.HISTORY
    val searchFavorites = query != null && section == LibrarySection.FAVORITES
    // 查找使用独立的滚动状态，退出后恢复原来的分组、浏览位置和海报锚点。
    val visibleHistoryGrid = if (searchHistory) rememberLazyGridState() else listState
    val visibleFavoritesGrid = if (searchFavorites) rememberLazyGridState() else favoritesGridState
    BackHandler(enabled = isLibraryActive && !confirmClear && (query != null || editing)) {
        query = null
        editing = false
    }
    LaunchedEffect(section) {
        if (section != LibrarySection.HISTORY) {
            editing = false
            confirmClear = false
            selectedHistoryIds.clear()
        }
    }
    LaunchedEffect(editing) {
        if (!editing) selectedHistoryIds.clear()
    }

    // repository.history 是可变的 SnapshotStateList，必须用 derivedStateOf 产出不可变快照，
    // 避免 remember(history) 因同一引用误判未变化而导致删除/清空后列表不刷新。
    val history by remember(repository, returnOrder) {
        derivedStateOf {
            if (returnOrder == null) repository.history.toList()
            else {
                val remaining = repository.history.associateByTo(LinkedHashMap()) { it.movieId }
                returnOrder.mapNotNull { remaining.remove(it) } + remaining.values
            }
        }
    }
    LaunchedEffect(history) {
        if (history.isEmpty()) {
            editing = false
            confirmClear = false
            selectedHistoryIds.clear()
        } else if (selectedHistoryIds.isNotEmpty()) {
            val validIds = history.mapTo(hashSetOf()) { it.movieId }
            selectedHistoryIds.removeAll { it !in validIds }
        }
    }
    val favorites by remember(tvBox) { derivedStateOf { tvBox?.favorites.orEmpty() } }
    val historyByMovieId = remember(history, favorites, repository) {
        history.associateByTo(linkedMapOf()) { it.movieId }.apply {
            favorites.forEach { film -> repository.historyFor(film.id)?.let { put(film.id, it) } }
        }
    }
    val updatedIds = tvBox?.newEpisodes.orEmpty().mapTo(hashSetOf()) { tvBox?.favoriteId(it) ?: it }
    var episodeHighs by remember(tvBox) { mutableStateOf(emptyMap<String, Int>()) }
    LaunchedEffect(tvBox, history, isLibraryActive, favorites) {
        if (tvBox != null && isLibraryActive && favorites.isNotEmpty()) {
            episodeHighs = withContext(Dispatchers.IO) { tvBox.highestEpisodes() }
        }
    }
    val collectionSnapshot = collectionsStore?.snapshot?.let { tvBox?.unifiedCollections(it) ?: it }
    var selectedFavFilter by remember { mutableStateOf("ALL") }
    LaunchedEffect(openUpdates) {
        if (openUpdates) {
            sectionPager.scrollToPage(LibrarySection.FAVORITES.ordinal)
            query = null
            selectedFavFilter = if (updatedIds.isEmpty()) "ALL" else "UPDATED"
            favoritesGridState.scrollToItem(0)
            onUpdatesOpened()
        }
    }
    var confirmDeleteCollection by remember { mutableStateOf<CustomCollection?>(null) }
    val customCollections = collectionSnapshot?.collections.orEmpty()
    LaunchedEffect(selectedFavFilter, customCollections) {
        if (selectedFavFilter.startsWith("COL:") && customCollections.none { it.id == selectedFavFilter.removePrefix("COL:") }) {
            selectedFavFilter = "ALL"
        }
    }
    val statuses = remember(favorites, historyByMovieId, collectionSnapshot, episodeHighs) {
        favorites.associate { movie ->
            movie.id to LibraryCollectionsLogic.effectiveStatus(
                movie, historyByMovieId[movie.id], collectionSnapshot?.statusByMovie?.get(movie.id), episodeHighs[movie.id] ?: 0,
            )
        }
    }
    val favoriteQuery = if (searchFavorites) query else null
    val displayedFavorites = remember(favorites, selectedFavFilter, favoriteQuery, updatedIds, customCollections, statuses) {
        filterLibraryFavorites(favorites, selectedFavFilter, favoriteQuery, updatedIds, customCollections, statuses)
    }
    val offlineRecords = offlineCache?.state?.records.orEmpty()
    val offlineCount = offlineRecords.size
    val activeDownloads = remember(offlineRecords) {
        offlineRecords.count {
            it.status == OfflineStatus.DOWNLOADING || it.status == OfflineStatus.QUEUED || it.status == OfflineStatus.WAITING
        }
    }
    val scrollMotion = rememberScrollGlassMotion()
    val gridSpringChain = rememberGridSpringChainState(enabled = isLibraryActive)
    val density = LocalDensity.current
    val libraryTopScrimRampPx = with(density) { 48.dp.toPx() }
    val activeLibraryGrid = when (section) {
        LibrarySection.HISTORY -> visibleHistoryGrid
        LibrarySection.FAVORITES -> visibleFavoritesGrid
        LibrarySection.OFFLINE -> offlineGridState
    }
    // A search owns a temporary grid. A tab re-tap must not move the saved browsing position.
    if (searchGridForDock != null && (searchHistory || searchFavorites)) {
        DisposableEffect(searchGridForDock, activeLibraryGrid) {
            searchGridForDock.value = activeLibraryGrid
            onDispose {
                if (searchGridForDock.value === activeLibraryGrid) searchGridForDock.value = null
            }
        }
    }
    val libraryTopScrimProgress by remember(activeLibraryGrid, libraryTopScrimRampPx) {
        derivedStateOf {
            resolveTopEdgeScrimProgress(
                firstVisibleIndex = activeLibraryGrid.firstVisibleItemIndex,
                firstVisibleOffsetPx = activeLibraryGrid.firstVisibleItemScrollOffset,
                rampDistancePx = libraryTopScrimRampPx,
            )
        }
    }
    val deferHistoryPosters by remember(visibleHistoryGrid) { derivedStateOf { visibleHistoryGrid.isScrollInProgress } }
    val deferFavoritePosters by remember(visibleFavoritesGrid) { derivedStateOf { visibleFavoritesGrid.isScrollInProgress } }

    // 跨午夜自动刷新「今天 / 近 7 天 / 更早」分组。
    var dayStamp by remember { mutableIntStateOf(currentCalendarDayStamp()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            val next = currentCalendarDayStamp()
            if (next != dayStamp) dayStamp = next
        }
    }
    val (todayStartMillis, weekStartMillis) = remember(dayStamp) {
        val cal = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val todayStart = cal.timeInMillis
        cal.add(Calendar.DAY_OF_YEAR, -6)
        todayStart to cal.timeInMillis
    }
    val historyEntries = remember(repository, history) {
        history.mapNotNull { record -> repository.getMovie(record.movieId)?.let { it to record } }
    }
    val historyQuery = if (searchHistory) query.orEmpty() else ""
    val groupedHistory = remember(historyEntries, historyQuery, todayStartMillis, weekStartMillis) {
        groupLibraryHistory(historyEntries, historyQuery, todayStartMillis, weekStartMillis)
    }
    val reducedMotion = LocalReducedMotion.current

    fun selectSection(index: Int) {
        val target = index.coerceIn(LibrarySection.entries.indices)
        if (sectionPager.currentPage == target && !sectionNavigation.isTransitioning) {
            val targetGrid = when (LibrarySection.entries[target]) {
                LibrarySection.HISTORY -> visibleHistoryGrid
                LibrarySection.FAVORITES -> visibleFavoritesGrid
                LibrarySection.OFFLINE -> offlineGridState
            }
            if (targetGrid.firstVisibleItemIndex > 0 || targetGrid.firstVisibleItemScrollOffset > 0) {
                scope.launch { targetGrid.animateScrollToItem(0) }
            }
            return
        }
        if (target != LibrarySection.HISTORY.ordinal) editing = false
        sectionNavigation.navigateTo(target)
    }

    val windowLayout = LocalWindowLayout.current
    val horizontalInset = if (windowLayout.isWide) Theme.Space.XXLarge else Theme.ScrollGlass.PageInset
    val showBatchDock = editing && section == LibrarySection.HISTORY && selectedHistoryIds.isNotEmpty()

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        LibraryHeader(
            section = section,
            horizontalInset = horizontalInset,
            hasEntries = when (section) {
                LibrarySection.HISTORY -> history.isNotEmpty()
                LibrarySection.FAVORITES -> favorites.isNotEmpty()
                LibrarySection.OFFLINE -> false
            },
            editing = editing,
            onToggleEditing = { editing = !editing; confirmClear = false },
            onOpenSettings = onOpenSettings,
            settingsAnchorModifier = settingsAnchorModifier,
            query = query,
            onQueryChange = { next ->
                if (next != null && query != null && next != query) {
                    val grid = if (searchHistory) visibleHistoryGrid else visibleFavoritesGrid
                    grid.requestScrollToItem(0)
                }
                query = next
            },
            matchCount = if (searchFavorites) displayedFavorites.size else groupedHistory.sumOf { it.second.size },
            active = isLibraryActive,
        ) {
            CompositionLocalProvider(LocalGlassTuning provides (switcherGlassTuning ?: LocalGlassTuning.current)) {
                Box(
                    Modifier.fillMaxWidth().momoLedge(
                        id = "library-switcher",
                        kind = MomoLedgeKind.BAR,
                        cornerRadius = Theme.Radius.Pill,
                        allowPeekBehind = false,
                        isFixed = true,
                        label = "片库切换栏",
                    ),
                ) {
                    LibrarySectionSwitcher(
                        selectedIndex = section.ordinal,
                        historyCount = history.size,
                        favoriteCount = favorites.size,
                        offlineCount = offlineCount,
                        activeDownloads = activeDownloads,
                        linkedPosition = sectionNavigation.position,
                        onSelect = ::selectSection,
                        onPagerDragStart = sectionNavigation::beginDrag,
                        onPagerDragPosition = sectionNavigation::dragTo,
                        onPagerDragEnd = { target, velocity ->
                            if (target != LibrarySection.HISTORY.ordinal) editing = false
                            sectionNavigation.finishDrag(target, velocity)
                        },
                        onPagerDragCancel = sectionNavigation::cancelDrag,
                        glassEnabled = switcherGlassEnabled,
                    )
                }
            }
        }

        Box(Modifier.fillMaxWidth().weight(Theme.Size.Weight)) {
        HorizontalPager(
            state = sectionPager,
            modifier = Modifier.fillMaxSize(),
            beyondViewportPageCount = 1,
            userScrollEnabled = true,
            pageNestedScrollConnection = rememberHorizontalPageConnection(sectionPager),
            key = { LibrarySection.entries[it].name },
        ) { pageIndex ->
            when (LibrarySection.entries[pageIndex]) {
                LibrarySection.HISTORY -> {
                    LazyVerticalGrid(
                        columns = if (historyWall && !editing && !searchHistory) GridCells.Adaptive(96.dp) else GridCells.Adaptive(Theme.Layout.HistoryCardMinWidth),
                        Modifier.fillMaxSize().nestedScroll(scrollMotion.connection),
                        state = visibleHistoryGrid,
                        contentPadding = PaddingValues(
                            start = horizontalInset,
                            end = horizontalInset,
                            top = Theme.Space.Small,
                            bottom = bottomPadding + Theme.Space.Medium + if (showBatchDock) 76.dp else 0.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(Theme.ScrollGlass.ItemSpacing),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                    ) {
                        if (!searchHistory && !editing) {
                            item(key = "cinema-library", contentType = "library", span = { GridItemSpan(maxLineSpan) }) {
                                CinemaLibraryHeader(repository, history, favorites, dayStamp, ticketCount, ticketItems, diaryCount,
                                    onOpenTickets, onOpenDiary, onAnnual, onOpenWatchReport, historyWall) { historyWall = !historyWall }
                            }
                        }
                        if (!searchHistory && !editing && watchReport != null && shouldShowWatchStatsSummary(watchReport.totalSeconds) && onOpenWatchReport != null) {
                            item(key = "history-watch-toggle", span = { GridItemSpan(maxLineSpan) }) {
                                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .petObstacle().hapticClickable { statsExpanded = !statsExpanded }, verticalAlignment = Alignment.CenterVertically) {
                                    WallpaperText("近期观影统计", Modifier.weight(1f), style = Theme.Type.Label)
                                    AppText(if (statsExpanded) "收起" else "展开", style = Theme.Type.Caption, color = Theme.Colors.Accent)
                                }
                            }
                            if (statsExpanded)
                            item(key = "history-watch-stats", contentType = "watch-stats", span = { GridItemSpan(maxLineSpan) }) {
                                Box(
                                    Modifier.fillMaxWidth().momoLedge(
                                        id = "library-watch-stats",
                                        kind = MomoLedgeKind.CARD,
                                        cornerRadius = Theme.Radius.Card,
                                        allowPeekBehind = true,
                                        label = "观影统计",
                                    ),
                                ) {
                                    WatchStatsSummaryCard(watchReport, scrollMotion, onOpenWatchReport)
                                }
                            }
                        }
                        if (!searchHistory && editing && history.isNotEmpty()) {
                            item(key = "history-management", contentType = "management", span = { GridItemSpan(maxLineSpan) }) {
                                val allMovieIds = groupedHistory.flatMap { (_, items) -> items.map { it.second.movieId } }
                                val allSelected = allMovieIds.isNotEmpty() && selectedHistoryIds.size >= allMovieIds.size
                                ScrollGlassContainer(Modifier.fillMaxWidth(), motion = scrollMotion) {
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                                    ) {
                                        Column(Modifier.weight(Theme.Size.Weight), verticalArrangement = Arrangement.spacedBy(Theme.Space.Tiny)) {
                                            WallpaperText(
                                                if (selectedHistoryIds.isNotEmpty()) "已选 ${selectedHistoryIds.size} / ${allMovieIds.size} 部" else "批量管理历史",
                                                style = Theme.Type.Label,
                                                color = Theme.Colors.Text,
                                            )
                                            WallpaperText(
                                                "点选影片即可批量删除或加入收藏",
                                                style = Theme.Type.Caption,
                                                color = Theme.Colors.Secondary,
                                            )
                                        }
                                        Box(
                                            Modifier.heightIn(min = 44.dp)
                                                .clip(RoundedCornerShape(Theme.Radius.Pill))
                                                .background(Theme.Colors.AccentSurface.copy(alpha = 0.72f))
                                                .petObstacle().hapticClickable {
                                                    if (allSelected) {
                                                        selectedHistoryIds.clear()
                                                    } else {
                                                        selectedHistoryIds.clear()
                                                        selectedHistoryIds.addAll(allMovieIds)
                                                    }
                                                }
                                                .padding(horizontal = Theme.Space.Medium),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            AppText(
                                                if (allSelected) "取消全选" else "全选",
                                                style = Theme.Type.Label,
                                                color = Theme.Colors.Accent,
                                            )
                                        }
                                        Box(
                                            Modifier.heightIn(min = 44.dp)
                                                .clip(RoundedCornerShape(Theme.Radius.Pill))
                                                .background(Theme.Colors.Danger.copy(alpha = .16f))
                                                .petObstacle().hapticClickable { confirmClear = true }
                                                .padding(horizontal = Theme.Space.Medium),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            AppText("清空", style = Theme.Type.Label, color = Theme.Colors.Danger)
                                        }
                                    }
                                }
                            }
                        }
                        var historyLedgeBudget = 3
                        groupedHistory.forEach { (bucket, entries) ->
                            item(key = "bucket-${bucket.name}", contentType = "bucket-header", span = { GridItemSpan(maxLineSpan) }) {
                                LibraryHistoryGroup(bucket.label, entries.size)
                            }
                            itemsIndexed(entries, key = { _, item -> item.second.movieId }, contentType = { _, _ -> "watch-history" }) { entryIdx, (movie, record) ->
                                val isSelected = record.movieId in selectedHistoryIds
                                val allowCardLedge = !editing && !searchHistory && !historyWall && entryIdx < historyLedgeBudget
                                if (historyWall && !editing && !searchHistory) {
                                    FavoritePosterWallTile(movie, null,
                                        if (isHistoryWatched(record)) "已看完" else resolveResumeSubtitle(movie, record, compact = true),
                                        deferHistoryPosters, heroState, onOpen = { onOpenMovie(movie, record) },
                                        onManageCollections = { editing = true; selectedHistoryIds.add(record.movieId) },
                                        slot = "history-wall")
                                } else Box(
                                    if (allowCardLedge) {
                                        Modifier.fillMaxWidth().momoLedge(
                                            id = "library-history-${record.movieId}",
                                            kind = MomoLedgeKind.CARD,
                                            cornerRadius = Theme.Radius.Card,
                                            allowPeekBehind = true,
                                            label = movie.title,
                                        )
                                    } else Modifier.fillMaxWidth(),
                                ) {
                                    PlaybackHistoryGlassContainer(
                                        movie = movie,
                                        record = record,
                                        motion = scrollMotion,
                                        loadingDeferred = deferHistoryPosters,
                                        compact = true,
                                        editing = editing,
                                        selected = isSelected,
                                        heroState = heroState,
                                        allowSwipeToDelete = !searchHistory,
                                        onOpen = { onOpenMovie(movie, record) },
                                        onToggleSelect = {
                                            if (isSelected) selectedHistoryIds.remove(record.movieId)
                                            else selectedHistoryIds.add(record.movieId)
                                        },
                                        onDelete = {
                                            selectedHistoryIds.remove(movie.id)
                                            removeHistory(listOf(record), "已移除「${movie.title}」记录")
                                        },
                                    )
                                }
                            }
                            historyLedgeBudget = (historyLedgeBudget - entries.size).coerceAtLeast(0)
                        }
                        if (groupedHistory.isEmpty()) {
                            item(key = "history-empty", contentType = "empty", span = { GridItemSpan(maxLineSpan) }) {
                                if (searchHistory && historyQuery.isNotBlank()) {
                                    LibraryNoMatches(scrollMotion) {
                                        visibleHistoryGrid.requestScrollToItem(0)
                                        query = ""
                                    }
                                } else {
                                    LibraryEmptyState(LibrarySection.HISTORY, scrollMotion, onBrowse)
                                }
                            }
                        }
                    }
                }

                LibrarySection.FAVORITES -> {
                    val updatedFavorites = remember(favorites, updatedIds) {
                        favorites.filter { it.id in updatedIds }
                    }
                    val approxFavCols = ((windowLayout.contentWidthDp - horizontalInset.value * 2) / 112f)
                        .toInt().coerceAtLeast(2)
                    LazyVerticalGrid(
                        columns = if (favoritesPosterWall) GridCells.Adaptive(112.dp) else GridCells.Adaptive(Theme.Layout.HistoryCardMinWidth),
                        Modifier.fillMaxSize()
                            .nestedScroll(scrollMotion.connection)
                            .nestedScroll(gridSpringChain.connection),
                        state = visibleFavoritesGrid,
                        contentPadding = PaddingValues(
                            start = horizontalInset,
                            end = horizontalInset,
                            top = Theme.Space.Small,
                            bottom = bottomPadding + Theme.Space.Medium,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(if (favoritesPosterWall) Theme.Space.Medium else Theme.ScrollGlass.ItemSpacing),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                    ) {
                        if (!searchFavorites && (favorites.isNotEmpty() || customCollections.isNotEmpty())) {
                            item(key = "check-favorites", span = { GridItemSpan(maxLineSpan) }) {
                                Row(
                                    Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                                ) {
                                    WallpaperText(
                                        tvBox?.favoriteCheckMessage?.ifBlank { "收藏追剧" } ?: "收藏追剧",
                                        modifier = Modifier.weight(1f),
                                        style = Theme.Type.Caption,
                                        color = Theme.Colors.Secondary,
                                        maxLines = 2,
                                    )
                                    if (tvBox != null && favorites.isNotEmpty()) {
                                        Box(
                                            Modifier.heightIn(min = 42.dp)
                                                .clip(RoundedCornerShape(Theme.Radius.Pill))
                                                .petObstacle().hapticClickable(enabled = !tvBox.checkingFavorites) {
                                                    scope.launch { tvBox.refreshFavorites(automatic = false) }
                                                }
                                                .padding(horizontal = Theme.Space.Small),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            AppText(
                                                if (tvBox.checkingFavorites) "检查中…" else "检查新集",
                                                style = Theme.Type.Label,
                                                color = Theme.Colors.Accent,
                                            )
                                        }
                                    }
                                    if (favorites.isNotEmpty()) {
                                        Box(
                                            Modifier.heightIn(min = 42.dp)
                                                .clip(RoundedCornerShape(Theme.Radius.Pill))
                                                .background(Theme.Colors.AccentSurface.copy(alpha = 0.65f))
                                                .petObstacle().hapticClickable { favoritesPosterWall = !favoritesPosterWall }
                                                .padding(horizontal = Theme.Space.Medium),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            AppText(
                                                if (favoritesPosterWall) "列表视图" else "海报墙",
                                                style = Theme.Type.Caption,
                                                color = Theme.Colors.Accent,
                                            )
                                        }
                                    }
                                }
                            }
                            if (collectionsStore != null) {
                                item(key = "favorites-filter-bar", contentType = "filter-bar", span = { GridItemSpan(maxLineSpan) }) {
                                    val updatedCount = updatedFavorites.size
                                    Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                        Row(
                                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            PlayerChip("全部 ${favorites.size}", { selectedFavFilter = "ALL" }, selected = selectedFavFilter == "ALL", glass = true)
                                            if (updatedCount > 0 || selectedFavFilter == "UPDATED") {
                                                PlayerChip("有更新 $updatedCount", { selectedFavFilter = "UPDATED" }, selected = selectedFavFilter == "UPDATED", glass = true)
                                            }
                                            WatchStatusGroup.entries.forEach { group ->
                                                val key = "STATUS:${group.key}"
                                                val cnt = statuses.values.count { it == group }
                                                PlayerChip("${group.label} $cnt", { selectedFavFilter = key }, selected = selectedFavFilter == key, glass = true)
                                            }
                                            customCollections.forEach { col ->
                                                val key = "COL:${col.id}"
                                                val cnt = favorites.count { it.id in col.movieIds }
                                        CollectionCover(col.name, cnt, favorites.filter { it.id in col.movieIds }.take(3),
                                            selectedFavFilter == key) { selectedFavFilter = key }
                                            }
                                            PlayerChip("+ 新建夹", {
                                                onEditCollection?.invoke(null) { newId ->
                                                    selectedFavFilter = "COL:$newId"
                                                }
                                            }, glass = true)
                                        }
                                        val activeCol = if (selectedFavFilter.startsWith("COL:")) {
                                            customCollections.firstOrNull { it.id == selectedFavFilter.removePrefix("COL:") }
                                        } else null
                                        if (activeCol != null) {
                                            Row(
                                                Modifier.fillMaxWidth().padding(horizontal = Theme.Space.XSmall),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                                            ) {
                                                WallpaperText("收藏夹「${activeCol.name}」", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.weight(1f), maxLines = 1)
                                                Box(
                                                    Modifier.heightIn(min = 44.dp)
                                                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                                                        .background(Theme.Colors.AccentSurface.copy(alpha = 0.50f))
                                                        .petObstacle().hapticClickable { onEditCollection?.invoke(activeCol) {} }
                                                        .padding(horizontal = Theme.Space.Medium),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    AppText("重命名", style = Theme.Type.Caption, color = Theme.Colors.Accent)
                                                }
                                                Box(
                                                    Modifier.heightIn(min = 44.dp)
                                                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                                                        .background(Theme.Colors.Danger.copy(alpha = 0.14f))
                                                        .petObstacle().hapticClickable { confirmDeleteCollection = activeCol }
                                                        .padding(horizontal = Theme.Space.Medium),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    AppText("删除", style = Theme.Type.Caption, color = Theme.Colors.Danger)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            // 片源检查没有上线日期，仅展示可确认的正片集号。
                            if (updatedFavorites.isNotEmpty() && selectedFavFilter == "ALL") {
                                item(key = "favorites-today-updates", contentType = "today-updates", span = { GridItemSpan(maxLineSpan) }) {
                                    Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                        Row(
                                            Modifier.fillMaxWidth().padding(horizontal = Theme.Space.XSmall),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            WallpaperText("追更动态", style = Theme.Type.Label, color = Theme.Colors.Accent)
                                            WallpaperText("${updatedFavorites.size} 部有新集", style = Theme.Type.NumericMicro, color = Theme.Colors.Secondary)
                                        }
                                        LazyRow(
                                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            lazyRowItems(updatedFavorites, key = { "upd-${it.id}" }) { updMovie ->
                                                val rec = historyByMovieId[updMovie.id]
                                                val pillLabel = repository.tracking(updMovie, rec, true)?.label ?: "有新集"
                                                ScrollGlassContainer(Modifier.width(228.dp), motion = scrollMotion) {
                                                    Row(
                                                        Modifier.fillMaxWidth()
                                                            .hapticClickable {
                                                                heroState?.selectNextSlot("favorites-upd")
                                                                openFavorite(updMovie, rec)
                                                            }
                                                            .padding(Theme.Space.Small),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                                                    ) {
                                                        AssetImage(
                                                            updMovie.poster,
                                                            updMovie.title,
                                                            Modifier.width(44.dp)
                                                                .aspectRatio(Theme.Size.CoverAspect)
                                                                .heroPosterAnchor(heroState, updMovie.id, slot = "favorites-upd", artwork = updMovie.poster, cornerRadius = Theme.Radius.Poster)
                                                                .clip(RoundedCornerShape(Theme.Radius.Poster)),
                                                            contentScale = ContentScale.Crop,
                                                            alignment = HeroPosterAlignment,
                                                        )
                                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                                            WallpaperText(updMovie.title, style = Theme.Type.Label, maxLines = 1)
                                                            Box(
                                                                Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                                                                    .background(Theme.Colors.AccentSurface)
                                                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                                                            ) {
                                                                AppText(pillLabel, style = Theme.Type.Caption, color = Theme.Colors.Accent, maxLines = 2)
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (favorites.isEmpty()) {
                            item(key = "favorites-empty", contentType = "empty", span = { GridItemSpan(maxLineSpan) }) {
                                LibraryEmptyState(LibrarySection.FAVORITES, scrollMotion, onBrowse)
                            }
                        } else {
                            if (displayedFavorites.isEmpty()) {
                                item(key = "favorites-filter-empty", contentType = "empty", span = { GridItemSpan(maxLineSpan) }) {
                                    LibraryNoMatches(scrollMotion, filteredGroup = !searchFavorites) {
                                        visibleFavoritesGrid.requestScrollToItem(0)
                                        if (searchFavorites) query = "" else selectedFavFilter = "ALL"
                                    }
                                }
                            }
                            itemsIndexed(
                                displayedFavorites,
                                key = { _, it -> "fav-${if (favoritesPosterWall) "wall" else "list"}-${it.id}" },
                                contentType = { _, _ -> if (favoritesPosterWall) "favorite-poster" else "favorite-card" },
                            ) { favIndex, movie ->
                                val rec = historyByMovieId[movie.id]
                                val hasNew = movie.id in updatedIds
                                val trackingBadge = repository.tracking(movie, rec, hasNew)
                                val statusGroup = statuses[movie.id]
                                val movieFolders = customCollections.filter { movie.id in it.movieIds }
                                if (favoritesPosterWall) {
                                    FavoritePosterWallTile(
                                        movie = movie,
                                        trackingBadge = trackingBadge,
                                        statusLabel = statusGroup?.label,
                                        loadingDeferred = deferFavoritePosters,
                                        heroState = heroState,
                                        springWaveOffsetPx = {
                                            computeGridSpringWaveOffsetPx(
                                                impulsePx = gridSpringChain.impulsePx,
                                                itemIndex = favIndex,
                                                firstVisibleIndex = (visibleFavoritesGrid.firstVisibleItemIndex - 1).coerceAtLeast(0),
                                                columns = approxFavCols,
                                                density = density.density,
                                            )
                                        },
                                        onOpen = {
                                            heroState?.selectNextSlot("favorites")
                                            openFavorite(movie, rec)
                                        },
                                        onManageCollections = onManageMovieCollections?.let { cb -> { cb(movie) } },
                                    )
                                } else {
                                    ScrollGlassContainer(Modifier.fillMaxWidth(), motion = scrollMotion) {
                                        Row(
                                            Modifier.fillMaxWidth().heightIn(min = Theme.ScrollGlass.CompactHistoryHeight).padding(Theme.Space.Medium),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                                        ) {
                                            Row(
                                                Modifier.weight(Theme.Size.Weight)
                                                    .clip(RoundedCornerShape(Theme.Radius.Control))
                                                    .hapticClickable {
                                                        heroState?.selectNextSlot("favorites")
                                                        openFavorite(movie, rec)
                                                    },
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                                            ) {
                                                AssetImage(
                                                    movie.poster, movie.title,
                                                    Modifier.width(Theme.ScrollGlass.CompactPosterWidth)
                                                        .aspectRatio(Theme.Size.CoverAspect)
                                                        .heroPosterAnchor(heroState, movie.id, slot = "favorites", artwork = movie.poster, cornerRadius = Theme.Radius.Poster)
                                                        .clip(RoundedCornerShape(Theme.Radius.Poster))
                                                        .libraryPosterTrim(),
                                                    contentScale = ContentScale.Crop,
                                                    alignment = HeroPosterAlignment,
                                                    loadingDeferred = deferFavoritePosters,
                                                )
                                                Column(Modifier.weight(Theme.Size.Weight), verticalArrangement = Arrangement.spacedBy(Theme.Space.Tiny)) {
                                                    WallpaperText(movie.title, style = Theme.Type.Label, maxLines = 2)
                                                    val details = listOf(movie.year, movie.region, movie.genres)
                                                        .filter { it.isNotBlank() }.joinToString(" · ")
                                                    if (details.isNotBlank()) {
                                                        WallpaperText(details, style = Theme.Type.Micro, color = Theme.Colors.Muted, maxLines = 1)
                                                    }
                                                    if (rec != null && rec.positionMillis > 0 && !isHistoryWatched(rec)) {
                                                        val ep = episodeLabel(movie, rec.displayEpisode)
                                                        WallpaperText("续播 · $ep · ${formatTime(rec.positionMillis)}",
                                                            style = Theme.Type.Caption, color = Theme.Colors.Accent, maxLines = 1)
                                                    }
                                                    if (trackingBadge != null) {
                                                        WallpaperText(
                                                            trackingBadge.label,
                                                            style = Theme.Type.Caption,
                                                            color = if (trackingBadge.hasNewUpdate) Theme.Colors.Accent else Theme.Colors.Secondary,
                                                            maxLines = 2,
                                                        )
                                                    } else if (movie.status.isNotBlank()) {
                                                        WallpaperText(movie.status, style = Theme.Type.Micro, color = Theme.Colors.Secondary, maxLines = 1)
                                                    }
                                                    if (statusGroup != null || movieFolders.isNotEmpty()) {
                                                        val tagText = buildList {
                                                            statusGroup?.let { add(it.label) }
                                                            movieFolders.take(2).forEach { add(it.name) }
                                                        }.joinToString(" · ")
                                                        WallpaperText(tagText, style = Theme.Type.Micro, color = Theme.Colors.Muted, maxLines = 1)
                                                    }
                                                }
                                            }
                                            Column(
                                                horizontalAlignment = Alignment.End,
                                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                FavoriteButton(
                                                    isFavorite = true,
                                                    onClick = {
                                                        val undo = tvBox?.removeFavoriteWithUndo(movie)
                                                        onUndoNotice?.invoke("已取消收藏「${movie.title}」") { undo?.invoke() }
                                                    },
                                                    title = movie.title,
                                                )
                                                if (onManageMovieCollections != null) {
                                                    Box(
                                                        Modifier.heightIn(min = 44.dp)
                                                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                                                            .background(Theme.Colors.AccentSurface.copy(alpha = 0.55f))
                                                            .petObstacle().hapticClickable { onManageMovieCollections(movie) }
                                                            .padding(horizontal = Theme.Space.Medium),
                                                        contentAlignment = Alignment.Center,
                                                    ) {
                                                        AppText("分组", style = Theme.Type.Caption, color = Theme.Colors.Accent)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                LibrarySection.OFFLINE -> {
                    CompositionLocalProvider(LocalGlassTuning provides (cacheGlassTuning ?: LocalGlassTuning.current)) {
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(Theme.Layout.HistoryCardMinWidth),
                            Modifier.fillMaxSize().nestedScroll(scrollMotion.connection),
                            state = offlineGridState,
                            contentPadding = PaddingValues(
                                start = horizontalInset,
                                end = horizontalInset,
                                top = Theme.Space.Small,
                                bottom = bottomPadding + Theme.Space.Medium,
                            ),
                            horizontalArrangement = Arrangement.spacedBy(Theme.ScrollGlass.ItemSpacing),
                            verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                        ) {
                            if (offlineCache != null && offlinePanelState != null && onOpenOfflineEpisode != null) {
                                offlineCacheItems(
                                    cache = offlineCache,
                                    panelState = offlinePanelState,
                                    motion = scrollMotion,
                                    downloadConcurrencyLabel = effectiveConcurrencyLabel,
                                    cacheLimitMb = cacheLimitMb,
                                    onOpenEpisode = onOpenOfflineEpisode,
                                    onBrowse = onBrowse,
                                )
                            } else {
                                item(key = "library-offline-empty", contentType = "offline", span = { GridItemSpan(maxLineSpan) }) {
                                    LibraryEmptyState(LibrarySection.OFFLINE, scrollMotion, onBrowse)
                                }
                            }
                        }
                    }
                }
            }
        }
        // ColorOS 17 顶部渐进边缘雾面：内容上滑至片库胶囊切换栏下方时柔和隐入。
        TopProgressiveEdgeScrim(
            intensity = libraryTopScrimProgress,
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
            scrimHeight = 28.dp,
            maxAlphaOverride = if (Theme.isDark) 0.65f else 0.72f,
        )
        }
    }

    // 多选模式底部浮动批量操作条：统一采用 ColorOS 17 零过冲底部展开/收回物理逻辑。
    AnimatedVisibility(
        visible = showBatchDock,
        modifier = Modifier.align(Alignment.BottomCenter)
            .padding(horizontal = horizontalInset)
            .padding(bottom = bottomPadding + Theme.Space.Small),
        enter = ColorOs17Motion.verticalBarEnter(reducedMotion, fromTop = false, withScale = true),
        exit = ColorOs17Motion.verticalBarExit(reducedMotion, toTop = false, withScale = true),
    ) {
        val count = selectedHistoryIds.size
        val dockShape = RoundedCornerShape(Theme.Radius.Pill)
        AmbientGlassSurface(
            modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth().petObstacle(),
            shape = dockShape,
            style = CatalogGlassStyle.BOTTOM_TABS,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
            ) {
                AppText(
                    "已选 $count 项",
                    style = Theme.Type.NumericLabel,
                    color = Theme.Colors.Secondary,
                    modifier = Modifier.weight(1f).padding(start = Theme.Space.Small),
                    maxLines = 1,
                )
                if (tvBox != null) {
                    Box(
                        Modifier.heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                            .background(Theme.Colors.AccentSurface)
                            .hapticClickable {
                                val targetIds = selectedHistoryIds.toList()
                                var added = 0
                                var failed = 0
                                targetIds.forEach { id ->
                                    if (!tvBox.isFavorite(id)) {
                                        val target = repository.getMovie(id)
                                        if (target != null && tvBox.setFavorite(target, true)) added++ else failed++
                                    }
                                }
                                selectedHistoryIds.clear()
                                editing = false
                                onNotice?.invoke(when {
                                    failed > 0 -> "新增 $added 部收藏，$failed 部片源不可用"
                                    added > 0 -> "已将 $added 部影片加入收藏"
                                    else -> "所选影片已在收藏中"
                                })
                            }
                            .padding(horizontal = Theme.Space.Large),
                        contentAlignment = Alignment.Center,
                    ) {
                        AppText("批量收藏 ($count)", style = Theme.Type.Label, color = Theme.Colors.Accent, maxLines = 1)
                    }
                }
                Box(
                    Modifier.heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(Theme.Colors.Danger)
                        .hapticClickable {
                            val targetIds = selectedHistoryIds.toList()
                            val removedRecords = targetIds.mapNotNull { historyByMovieId[it] }
                            removeHistory(removedRecords, "已移除 ${removedRecords.size} 条观看记录")
                            selectedHistoryIds.clear()
                            editing = false
                        }
                        .padding(horizontal = Theme.Space.Large),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText("删除 ($count)", style = Theme.Type.Label, color = Theme.Colors.OnDanger, maxLines = 1)
                }
            }
        }
    }
    }

    if (confirmClear) {
        GlassConfirmDialog(
            title = "清空全部观看历史？",
            body = "将删除全部 ${history.size} 条本地观看进度记录，收藏与离线缓存不受影响。",
            confirmLabel = "确认清空",
            onDismiss = { confirmClear = false },
            onConfirm = {
                onHistoryDeleted?.invoke(null)
                repository.clearHistory()
                confirmClear = false
                editing = false
            },
        )
    }

    if (offlineCache != null && offlinePanelState != null) {
        OfflineCacheDialogs(offlineCache, offlinePanelState)
    }

    confirmDeleteCollection?.let { targetCol ->
        GlassConfirmDialog(
            title = "删除收藏夹「${targetCol.name}」？",
            body = "仅移除此自定义收藏夹，里面的影片仍保留在「我的收藏」中。",
            confirmLabel = "确认删除",
            onDismiss = { confirmDeleteCollection = null },
            onConfirm = {
                collectionsStore?.deleteCollection(targetCol.id)
                if (selectedFavFilter == "COL:${targetCol.id}") selectedFavFilter = "ALL"
                onNotice?.invoke("已删除收藏夹「${targetCol.name}」")
                confirmDeleteCollection = null
            },
        )
    }
}

/** 收藏页海报墙模式卡片：2:3 全出血封面、右上角追更徽章、底部护底片名与长按快速分组。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FavoritePosterWallTile(
    movie: Movie,
    trackingBadge: SeriesTrackingBadge?,
    statusLabel: String?,
    loadingDeferred: Boolean,
    heroState: HeroTransitionState?,
    springWaveOffsetPx: () -> Float = { 0f },
    onOpen: () -> Unit,
    onManageCollections: (() -> Unit)?,
    slot: String = "favorites",
) {
    val radius = if (Theme.stylePack.isSignature) Theme.Radius.Poster else 16.dp
    val shape = RoundedCornerShape(radius)
    val feedback = LocalInteractionHaptics.current
    val reducedMotion = LocalReducedMotion.current
    Column(
        Modifier.fillMaxWidth().graphicsLayer {
            if (!reducedMotion) translationY = springWaveOffsetPx()
        },
        verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
    ) {
        Box(
            Modifier.fillMaxWidth()
                .aspectRatio(Theme.Size.CoverAspect)
                .heroPosterAnchor(heroState, movie.id, slot = slot, artwork = movie.poster, cornerRadius = radius)
                .clip(shape)
                .background(Theme.Colors.Surface)
                .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = 0.35f), shape)
                .combinedClickable(
                    onClick = {
                        feedback.tap()
                        onOpen()
                    },
                    onLongClick = onManageCollections?.let { cb ->
                        {
                            feedback.hold()
                            cb()
                        }
                    },
                ),
        ) {
            AssetImage(
                movie.poster,
                movie.title,
                Modifier.fillMaxSize().libraryPosterTrim(),
                contentScale = ContentScale.Crop,
                alignment = HeroPosterAlignment,
                loadingDeferred = loadingDeferred,
            )
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(48.dp)
                    .background(
                        Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))),
                    ),
            )
            val topBadgeText = trackingBadge?.takeIf { it.hasNewUpdate }?.let { badge ->
                badge.latest?.let { "更至第 $it 集" } ?: "有新集"
            }
            if (topBadgeText != null) {
                Box(
                    Modifier.align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(Theme.Colors.Accent)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    AppText(topBadgeText, style = Theme.Type.NumericMicro, color = Theme.Colors.OnAccent, maxLines = 1)
                }
            }
            val bottomTag = trackingBadge?.label?.takeIf { it.length <= 10 } ?: statusLabel ?: movie.status
            if (bottomTag.isNotBlank()) {
                AppText(
                    bottomTag,
                    style = Theme.Type.Micro,
                    color = Color.White.copy(alpha = 0.90f),
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.BottomStart).padding(horizontal = 7.dp, vertical = 5.dp),
                )
            }
        }
        WallpaperText(movie.title, style = Theme.Type.Caption, color = Theme.Colors.Text, maxLines = 1)
    }
}

/** 与底部导航栏同源的液态玻璃三段切换栏：支持点击弹簧联动、跟手横拖折射透镜与图标/文字连续过渡。 */
@Composable
private fun LibrarySectionSwitcher(
    selectedIndex: Int,
    historyCount: Int,
    favoriteCount: Int,
    offlineCount: Int,
    activeDownloads: Int,
    linkedPosition: State<Float>,
    onSelect: (Int) -> Unit,
    onPagerDragStart: () -> Unit,
    onPagerDragPosition: (Float) -> Unit,
    onPagerDragEnd: (Int, Float) -> Unit,
    onPagerDragCancel: () -> Unit,
    glassEnabled: Boolean,
) {
    val barWidth = if (LocalWindowLayout.current.isWide) Modifier.widthIn(max = Theme.Layout.NavMaxWidth) else Modifier
    val libraryNavShape = RoundedCornerShape(Theme.Radius.Pill)
    val isDarkBar = Theme.isDark
    val lowPowerBar = LocalGlassPerformanceMode.current
    val compactLabels = LocalDensity.current.fontScale > 1.2f || LocalWindowLayout.current.contentWidthDp < 360
    NavLiquidGlass(
        selectedIndex = selectedIndex,
        itemCount = LibrarySection.entries.size,
        modifier = barWidth.fillMaxWidth().height(54.dp).petObstacle()
            .liquidGlassShadow({ libraryNavShape }) { defaultLiquidGlassShadow(CatalogGlassStyle.BOTTOM_TABS, isDarkBar, lowPowerBar) },
        onSelected = onSelect,
        linkedPosition = linkedPosition,
        onPagerDragStart = onPagerDragStart,
        onPagerDragPosition = onPagerDragPosition,
        onPagerDragEnd = onPagerDragEnd,
        onPagerDragCancel = onPagerDragCancel,
        glassEnabled = glassEnabled,
        usePageBackdrop = false,
    ) { selectionPosition ->
        Row(Modifier.fillMaxSize().padding(Theme.NavGlass.CapsuleInset)) {
            LibrarySection.entries.forEachIndexed { index, item ->
                val iconPath = when (item) {
                    LibrarySection.HISTORY -> Theme.IconPaths.History
                    LibrarySection.FAVORITES -> Theme.IconPaths.Bookmark
                    LibrarySection.OFFLINE -> Theme.IconPaths.Download
                }
                val counted = when (item) {
                    LibrarySection.HISTORY -> if (historyCount > 0) "${item.shortLabel} $historyCount" else item.shortLabel
                    LibrarySection.FAVORITES -> if (favoriteCount > 0) "${item.shortLabel} $favoriteCount" else item.shortLabel
                    LibrarySection.OFFLINE -> formatOfflineTabLabel(offlineCount, activeDownloads)
                }
                val text = when {
                    compactLabels -> item.shortLabel
                    item == LibrarySection.OFFLINE && activeDownloads > 0 && counted.length > 9 -> "缓存 ↓$activeDownloads"
                    else -> counted
                }
                Row(
                    Modifier.weight(Theme.Size.Weight).fillMaxHeight()
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .hapticClickable { onSelect(index) }
                        .semantics {
                            contentDescription = item.label
                            role = Role.Tab
                            this.selected = selectedIndex == index
                        },
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(16.dp).graphicsLayer {
                            val iconDistance = kotlin.math.abs(selectionPosition.value - index)
                            val iconProximity = (Theme.Size.FullFraction - iconDistance / Theme.NavGlass.IconInfluenceRadius)
                                .coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                            val iconScale = 1f + 0.16f * iconProximity
                            scaleX = iconScale
                            scaleY = iconScale
                        },
                        contentAlignment = Alignment.Center,
                    ) {
                        AppIcon(iconPath, Modifier.fillMaxSize().graphicsLayer {
                            val d = kotlin.math.abs(selectionPosition.value - index)
                            val p = (Theme.Size.FullFraction - d / Theme.NavGlass.IconInfluenceRadius)
                                .coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                            alpha = 1f - p
                        }, tint = Theme.NavGlass.InactiveText)
                        AppIcon(iconPath, Modifier.fillMaxSize().graphicsLayer {
                            val d = kotlin.math.abs(selectionPosition.value - index)
                            val p = (Theme.Size.FullFraction - d / Theme.NavGlass.IconInfluenceRadius)
                                .coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                            alpha = p
                        }, tint = Theme.Colors.Accent)
                    }
                    Box(contentAlignment = Alignment.Center) {
                        AppText(text, style = Theme.Type.NumericLabel, color = Theme.NavGlass.InactiveText, maxLines = 1,
                            modifier = Modifier.graphicsLayer {
                                val d = kotlin.math.abs(selectionPosition.value - index)
                                val p = (Theme.Size.FullFraction - d / Theme.NavGlass.IconInfluenceRadius)
                                    .coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                                alpha = 1f - p
                            })
                        AppText(text, style = Theme.Type.NumericLabel, color = Theme.Colors.Accent, maxLines = 1,
                            modifier = Modifier.graphicsLayer {
                                val d = kotlin.math.abs(selectionPosition.value - index)
                                val p = (Theme.Size.FullFraction - d / Theme.NavGlass.IconInfluenceRadius)
                                    .coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                                alpha = p
                            })
                    }
                }
            }
        }
    }
}
