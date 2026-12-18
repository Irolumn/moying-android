package com.moying.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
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
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar
import kotlin.math.roundToInt

internal enum class LibrarySection(val label: String, val shortLabel: String) {
    HISTORY("观看历史", "历史"),
    FAVORITES("我的收藏", "收藏"),
    OFFLINE("离线缓存", "缓存"),
}

private enum class HistoryDateBucket(val label: String) {
    TODAY("今天"),
    THIS_WEEK("本周"),
    EARLIER("更早"),
}

private fun historyBucketFor(watchedAt: Long, todayStartMillis: Long, weekStartMillis: Long): HistoryDateBucket = when {
    watchedAt >= todayStartMillis -> HistoryDateBucket.TODAY
    watchedAt >= weekStartMillis -> HistoryDateBucket.THIS_WEEK
    else -> HistoryDateBucket.EARLIER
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
    onManageMovieCollections: ((Movie) -> Unit)? = null,
    onEditCollection: ((CustomCollection?, onCreated: (String) -> Unit) -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onNotice: ((String) -> Unit)? = null,
    onUndoNotice: ((String, () -> Unit) -> Unit)? = null,
    downloadConcurrencyLabel: String = "",
    cacheLimitMb: Int = CacheLimitTuning.DefaultLimitMb,
) {
    val tvBox = repository as? TvBoxMovieRepository
    val context = LocalContext.current
    val effectiveConcurrencyLabel = downloadConcurrencyLabel.ifBlank {
        PlaybackNetworkPreferences.readDownloadConcurrency(context).label
    }
    val offlinePanelState = offlineCache?.let { rememberOfflineCachePanelState(it) }
    var favoritesPosterWall by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val sectionNavigation = rememberScreenPagerState(sectionPager)
    val section = LibrarySection.entries[sectionPager.currentPage.coerceIn(LibrarySection.entries.indices)]
    var editing by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val selectedHistoryIds = remember { mutableStateListOf<String>() }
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
    val historyByMovieId = remember(history) { history.associateBy { it.movieId } }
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
    val favorites = tvBox?.favorites.orEmpty()
    val collectionSnapshot = collectionsStore?.snapshot
    var selectedFavFilter by remember { mutableStateOf("ALL") }
    var confirmDeleteCollection by remember { mutableStateOf<CustomCollection?>(null) }
    val customCollections = collectionSnapshot?.collections.orEmpty()
    LaunchedEffect(selectedFavFilter, customCollections) {
        if (selectedFavFilter.startsWith("COL:") && customCollections.none { it.id == selectedFavFilter.removePrefix("COL:") }) {
            selectedFavFilter = "ALL"
        }
    }
    val offlineRecords = offlineCache?.state?.records.orEmpty()
    val offlineCount = offlineRecords.size
    val activeDownloads = remember(offlineRecords) {
        offlineRecords.count {
            it.status == OfflineStatus.DOWNLOADING || it.status == OfflineStatus.QUEUED || it.status == OfflineStatus.WAITING
        }
    }
    val scrollMotion = rememberScrollGlassMotion()
    val deferHistoryPosters by remember(listState) { derivedStateOf { listState.isScrollInProgress } }
    val deferFavoritePosters by remember(favoritesGridState) { derivedStateOf { favoritesGridState.isScrollInProgress } }

    // 跨午夜自动刷新日期戳，确保「今天 / 本周 / 更早」分组永不过期。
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
    val groupedHistory = remember(repository, history, todayStartMillis, weekStartMillis) {
        val pairs = history.mapNotNull { record -> repository.getMovie(record.movieId)?.let { it to record } }
        HistoryDateBucket.entries.mapNotNull { bucket ->
            val items = pairs.filter { (_, rec) -> historyBucketFor(rec.watchedAt, todayStartMillis, weekStartMillis) == bucket }
            if (items.isEmpty()) null else bucket to items
        }
    }
    val reducedMotion = LocalReducedMotion.current

    fun selectSection(index: Int) {
        val target = index.coerceIn(LibrarySection.entries.indices)
        if (sectionPager.currentPage == target && !sectionNavigation.isTransitioning) {
            val targetGrid = when (LibrarySection.entries[target]) {
                LibrarySection.HISTORY -> listState
                LibrarySection.FAVORITES -> favoritesGridState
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
    val compactLandscapeHeader = windowLayout.useCompactLibraryHeader
    val horizontalInset = if (windowLayout.isWide) Theme.Space.XXLarge else Theme.ScrollGlass.PageInset
    val showBatchDock = editing && section == LibrarySection.HISTORY && selectedHistoryIds.isNotEmpty()

    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize()) {
        val effectiveTuning = switcherGlassTuning ?: LocalGlassTuning.current
        if (compactLandscapeHeader) {
            // 平板横屏单排集成顶栏：标题居左、三段玻璃切页胶囊居中、管理按钮居右，省下约 74dp 纵向空间。
            Box(
                Modifier.fillMaxWidth()
                    .padding(start = horizontalInset, end = horizontalInset, top = Theme.Space.Large, bottom = Theme.Space.Small)
                    .heightIn(min = 56.dp),
            ) {
                AppText("片库", style = Theme.Type.PageTitle, modifier = Modifier.align(Alignment.CenterStart))
                CompositionLocalProvider(LocalGlassTuning provides effectiveTuning) {
                    Box(Modifier.align(Alignment.Center).widthIn(max = 460.dp)) {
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
                androidx.compose.animation.AnimatedVisibility(
                    visible = section == LibrarySection.HISTORY && history.isNotEmpty(),
                    modifier = Modifier.align(Alignment.CenterEnd),
                    enter = fadeIn(AppleMotion.floatSnappy(reducedMotion)) +
                        scaleIn(initialScale = 0.92f, animationSpec = AppleMotion.floatSnappy(reducedMotion)),
                    exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) +
                        scaleOut(targetScale = 0.94f, animationSpec = AppleMotion.floatSnappy(reducedMotion)),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RollingNumericText(
                            value = history.size,
                            suffix = " 部",
                            style = Theme.Type.NumericCaption,
                            color = Theme.Colors.Muted,
                            modifier = Modifier.padding(end = Theme.Space.Small),
                        )
                        AmbientGlassSurface(
                            shape = RoundedCornerShape(Theme.Radius.Pill),
                            style = CatalogGlassStyle.SCROLL,
                            pressDeformation = true,
                            pressTier = JellyPressTier.LIGHT,
                        ) {
                            Box(
                                Modifier.height(Theme.Size.Touch)
                                    .hapticClickable { editing = !editing; confirmClear = false }
                                    .padding(horizontal = Theme.Space.Large),
                                contentAlignment = Alignment.Center,
                            ) {
                                AppText(if (editing) "完成" else "管理", style = Theme.Type.Label, color = Theme.Colors.Secondary)
                            }
                        }
                    }
                }
            }
        } else {
        Column(
            Modifier.fillMaxWidth()
                .padding(
                    start = horizontalInset,
                    end = horizontalInset,
                    top = Theme.ScrollGlass.PageInset,
                    bottom = Theme.Space.Small,
                ),
            verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = Theme.Size.Touch),
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WallpaperText("片库", style = Theme.Type.PageTitle, color = Theme.Colors.Text, modifier = Modifier.weight(Theme.Size.Weight))
                AnimatedVisibility(
                    visible = section == LibrarySection.HISTORY && history.isNotEmpty(),
                    enter = fadeIn(AppleMotion.floatSnappy(reducedMotion)) +
                        scaleIn(initialScale = 0.92f, animationSpec = AppleMotion.floatSnappy(reducedMotion)),
                    exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) +
                        scaleOut(targetScale = 0.94f, animationSpec = AppleMotion.floatSnappy(reducedMotion)),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RollingNumericText(
                            value = history.size,
                            suffix = " 部",
                            style = Theme.Type.NumericCaption,
                            color = Theme.Colors.Muted,
                            modifier = Modifier.padding(end = Theme.Space.Small),
                        )
                        AmbientGlassSurface(
                            shape = RoundedCornerShape(Theme.Radius.Pill),
                            style = CatalogGlassStyle.SCROLL,
                            pressDeformation = true,
                            pressTier = JellyPressTier.LIGHT,
                        ) {
                            Box(
                                Modifier.height(Theme.Size.Touch)
                                    .hapticClickable { editing = !editing; confirmClear = false }
                                    .padding(horizontal = Theme.Space.Large),
                                contentAlignment = Alignment.Center,
                            ) {
                                AppText(if (editing) "完成" else "管理", style = Theme.Type.Label, color = Theme.Colors.Secondary)
                            }
                        }
                    }
                }
                if (onOpenSettings != null && !windowLayout.useTabletSideRail) {
                    AmbientGlassSurface(
                        shape = RoundedCornerShape(Theme.Radius.Pill),
                        style = CatalogGlassStyle.SCROLL,
                        pressDeformation = true,
                        pressTier = JellyPressTier.LIGHT,
                    ) {
                        IconAction("设置", Theme.IconPaths.Settings, onOpenSettings, jelly = false)
                    }
                }
            }
            CompositionLocalProvider(LocalGlassTuning provides effectiveTuning) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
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
        }

        HorizontalPager(
            state = sectionPager,
            modifier = Modifier.fillMaxWidth().weight(Theme.Size.Weight),
            beyondViewportPageCount = 1,
            userScrollEnabled = true,
            pageNestedScrollConnection = rememberHorizontalPageConnection(sectionPager),
            key = { LibrarySection.entries[it].name },
        ) { pageIndex ->
            when (LibrarySection.entries[pageIndex]) {
                LibrarySection.HISTORY -> {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(Theme.Layout.HistoryCardMinWidth),
                        Modifier.fillMaxSize().nestedScroll(scrollMotion.connection),
                        state = listState,
                        contentPadding = PaddingValues(
                            start = horizontalInset,
                            end = horizontalInset,
                            top = Theme.Space.Small,
                            bottom = bottomPadding + if (showBatchDock) 76.dp else 0.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(Theme.ScrollGlass.ItemSpacing),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                    ) {
                        if (watchReport != null && shouldShowWatchStatsSummary(watchReport.totalSeconds) && onOpenWatchReport != null) {
                            item(key = "history-watch-stats", contentType = "watch-stats", span = { GridItemSpan(maxLineSpan) }) {
                                WatchStatsSummaryCard(watchReport, scrollMotion, onOpenWatchReport)
                            }
                        }
                        if (editing && history.isNotEmpty()) {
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
                                                .hapticClickable {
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
                                                .hapticClickable { confirmClear = true }
                                                .padding(horizontal = Theme.Space.Medium),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            AppText("清空", style = Theme.Type.Label, color = Theme.Colors.Danger)
                                        }
                                    }
                                }
                            }
                        }
                        groupedHistory.forEach { (bucket, entries) ->
                            item(key = "bucket-${bucket.name}", contentType = "bucket-header", span = { GridItemSpan(maxLineSpan) }) {
                                WallpaperText(
                                    bucket.label,
                                    style = Theme.Type.Label,
                                    color = Theme.Colors.Secondary,
                                    modifier = Modifier.padding(top = Theme.Space.XSmall, start = Theme.Space.XSmall),
                                )
                            }
                            items(entries, key = { it.second.movieId }, contentType = { "watch-history" }) { (movie, record) ->
                                val isSelected = record.movieId in selectedHistoryIds
                                PlaybackHistoryGlassContainer(
                                    movie = movie,
                                    record = record,
                                    motion = scrollMotion,
                                    loadingDeferred = deferHistoryPosters,
                                    compact = true,
                                    editing = editing,
                                    selected = isSelected,
                                    heroState = heroState,
                                    allowSwipeToDelete = true,
                                    onOpen = { onOpenMovie(movie, record) },
                                    onToggleSelect = {
                                        if (isSelected) selectedHistoryIds.remove(record.movieId)
                                        else selectedHistoryIds.add(record.movieId)
                                    },
                                    onDelete = {
                                        val removedMovie = movie
                                        val removedRecord = record
                                        selectedHistoryIds.remove(removedMovie.id)
                                        onHistoryDeleted?.invoke(removedMovie.id)
                                        repository.deleteHistory(removedMovie.id)
                                        onUndoNotice?.invoke("已移除「${removedMovie.title}」记录") {
                                            repository.saveHistory(removedRecord)
                                        }
                                    },
                                )
                            }
                        }
                        if (history.isEmpty()) {
                            item(key = "history-empty", contentType = "empty", span = { GridItemSpan(maxLineSpan) }) {
                                ScrollGlassContainer(Modifier.fillMaxWidth(), motion = scrollMotion) {
                                    Column(
                                        Modifier.fillMaxWidth().heightIn(min = Theme.ScrollGlass.MinHeight)
                                            .padding(horizontal = Theme.ScrollGlass.ContentPadding, vertical = Theme.Space.XXLarge),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large, Alignment.CenterVertically),
                                    ) {
                                        AppIcon(Theme.IconPaths.History, tint = Theme.Colors.Muted)
                                        WallpaperText("暂无观看记录", style = Theme.Type.Label, color = Theme.Colors.Secondary)
                                    }
                                }
                            }
                        }
                    }
                }

                LibrarySection.FAVORITES -> {
                    val updatedFavorites = remember(favorites, tvBox?.newEpisodes) {
                        favorites.filter { tvBox?.newEpisodes?.contains(it.id) == true }
                    }
                    LazyVerticalGrid(
                        columns = if (favoritesPosterWall) GridCells.Adaptive(112.dp) else GridCells.Adaptive(Theme.Layout.HistoryCardMinWidth),
                        Modifier.fillMaxSize().nestedScroll(scrollMotion.connection),
                        state = favoritesGridState,
                        contentPadding = PaddingValues(
                            start = horizontalInset,
                            end = horizontalInset,
                            top = Theme.Space.Small,
                            bottom = bottomPadding,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(if (favoritesPosterWall) Theme.Space.Medium else Theme.ScrollGlass.ItemSpacing),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                    ) {
                        if (favorites.isNotEmpty() || customCollections.isNotEmpty()) {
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
                                                .hapticClickable(enabled = !tvBox.checkingFavorites) {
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
                                                .hapticClickable { favoritesPosterWall = !favoritesPosterWall }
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
                                            if (updatedCount > 0) {
                                                PlayerChip("有更新 $updatedCount", { selectedFavFilter = "UPDATED" }, selected = selectedFavFilter == "UPDATED", glass = true)
                                            }
                                            WatchStatusGroup.entries.forEach { group ->
                                                val key = "STATUS:${group.key}"
                                                val cnt = favorites.count { m ->
                                                    collectionsStore.effectiveStatus(m, historyByMovieId[m.id], tvBox?.journal?.highestEpisode(m.id) ?: 0) == group
                                                }
                                                PlayerChip("${group.label} $cnt", { selectedFavFilter = key }, selected = selectedFavFilter == key, glass = true)
                                            }
                                            customCollections.forEach { col ->
                                                val key = "COL:${col.id}"
                                                val cnt = favorites.count { it.id in col.movieIds }
                                                PlayerChip("${col.name} $cnt", { selectedFavFilter = key }, selected = selectedFavFilter == key, glass = true)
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
                                                        .hapticClickable { onEditCollection?.invoke(activeCol) {} }
                                                        .padding(horizontal = Theme.Space.Medium),
                                                    contentAlignment = Alignment.Center,
                                                ) {
                                                    AppText("重命名", style = Theme.Type.Caption, color = Theme.Colors.Accent)
                                                }
                                                Box(
                                                    Modifier.heightIn(min = 44.dp)
                                                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                                                        .background(Theme.Colors.Danger.copy(alpha = 0.14f))
                                                        .hapticClickable { confirmDeleteCollection = activeCol }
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
                            // 今日追更横向速览带：新集更新的剧集置顶聚焦，一键续播新集。
                            if (updatedFavorites.isNotEmpty() && selectedFavFilter == "ALL") {
                                item(key = "favorites-today-updates", contentType = "today-updates", span = { GridItemSpan(maxLineSpan) }) {
                                    Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                        Row(
                                            Modifier.fillMaxWidth().padding(horizontal = Theme.Space.XSmall),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                        ) {
                                            WallpaperText("今日追更", style = Theme.Type.Label, color = Theme.Colors.Accent)
                                            WallpaperText("${updatedFavorites.size} 部有新集", style = Theme.Type.NumericMicro, color = Theme.Colors.Secondary)
                                        }
                                        LazyRow(
                                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            lazyRowItems(updatedFavorites, key = { "upd-${it.id}" }) { updMovie ->
                                                val rec = historyByMovieId[updMovie.id]
                                                val highestEp = tvBox?.journal?.highestEpisode(updMovie.id) ?: 0
                                                val badge = computeSeriesTrackingBadge(updMovie, rec, highestEp, hasNewUpdate = true)
                                                val pillLabel = when {
                                                    badge != null && badge.unwatchedCount > 0 -> "+${badge.unwatchedCount} 集新更新"
                                                    else -> "有新更新"
                                                }
                                                ScrollGlassContainer(Modifier.width(228.dp), motion = scrollMotion) {
                                                    Row(
                                                        Modifier.fillMaxWidth()
                                                            .hapticClickable {
                                                                heroState?.selectNextSlot("favorites-upd")
                                                                onOpenMovie(updMovie, rec)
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
                                                                AppText(pillLabel, style = Theme.Type.NumericMicro, color = Theme.Colors.Accent, maxLines = 1)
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
                                ScrollGlassContainer(Modifier.fillMaxWidth(), motion = scrollMotion) {
                                    Column(
                                        Modifier.fillMaxWidth().heightIn(min = Theme.ScrollGlass.MinHeight)
                                            .padding(horizontal = Theme.ScrollGlass.ContentPadding, vertical = Theme.Space.XXLarge),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium, Alignment.CenterVertically),
                                    ) {
                                        AppIcon(Theme.IconPaths.Bookmark, tint = Theme.Colors.Muted)
                                        WallpaperText("暂无收藏影片", style = Theme.Type.Label, color = Theme.Colors.Secondary)
                                        WallpaperText("长按首页海报或在播放页点书签即可收藏。", style = Theme.Type.Caption, color = Theme.Colors.Muted)
                                    }
                                }
                            }
                        } else {
                            val displayedFavorites = favorites.filter { movie ->
                                when {
                                    selectedFavFilter == "ALL" -> true
                                    selectedFavFilter == "UPDATED" -> tvBox?.newEpisodes?.contains(movie.id) == true
                                    selectedFavFilter.startsWith("STATUS:") && collectionsStore != null -> {
                                        val targetStatus = WatchStatusGroup.fromKey(selectedFavFilter.removePrefix("STATUS:"))
                                        targetStatus == null || collectionsStore.effectiveStatus(
                                            movie, historyByMovieId[movie.id], tvBox?.journal?.highestEpisode(movie.id) ?: 0,
                                        ) == targetStatus
                                    }
                                    selectedFavFilter.startsWith("COL:") -> {
                                        val colId = selectedFavFilter.removePrefix("COL:")
                                        customCollections.firstOrNull { it.id == colId }?.movieIds?.contains(movie.id) == true
                                    }
                                    else -> true
                                }
                            }.sortedByDescending { tvBox?.newEpisodes?.contains(it.id) == true }
                            if (displayedFavorites.isEmpty()) {
                                item(key = "favorites-filter-empty", contentType = "empty", span = { GridItemSpan(maxLineSpan) }) {
                                    ScrollGlassContainer(Modifier.fillMaxWidth(), motion = scrollMotion) {
                                        Column(
                                            Modifier.fillMaxWidth().heightIn(min = 120.dp).padding(Theme.Space.Large),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(Theme.Space.Small, Alignment.CenterVertically),
                                        ) {
                                            WallpaperText("该分组下暂无影片", style = Theme.Type.Label, color = Theme.Colors.Secondary)
                                            WallpaperText("可在影片卡片点「分组」或长按海报将其加入此分组。", style = Theme.Type.Caption, color = Theme.Colors.Muted)
                                        }
                                    }
                                }
                            }
                            items(
                                displayedFavorites,
                                key = { "fav-${if (favoritesPosterWall) "wall" else "list"}-${it.id}" },
                                contentType = { if (favoritesPosterWall) "favorite-poster" else "favorite-card" },
                            ) { movie ->
                                val rec = historyByMovieId[movie.id]
                                val highestEp = tvBox?.journal?.highestEpisode(movie.id) ?: 0
                                val hasNew = tvBox?.newEpisodes?.contains(movie.id) == true
                                val trackingBadge = computeSeriesTrackingBadge(movie, rec, highestEp, hasNew)
                                val statusGroup = collectionsStore?.effectiveStatus(movie, rec, highestEp)
                                val movieFolders = collectionsStore?.collectionsContaining(movie.id).orEmpty()
                                if (favoritesPosterWall) {
                                    FavoritePosterWallTile(
                                        movie = movie,
                                        trackingBadge = trackingBadge,
                                        statusLabel = statusGroup?.label,
                                        loadingDeferred = deferFavoritePosters,
                                        heroState = heroState,
                                        onOpen = {
                                            heroState?.selectNextSlot("favorites")
                                            onOpenMovie(movie, rec)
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
                                                        onOpenMovie(movie, rec)
                                                    },
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                                            ) {
                                                AssetImage(
                                                    movie.poster, movie.title,
                                                    Modifier.width(Theme.ScrollGlass.CompactPosterWidth)
                                                        .aspectRatio(Theme.Size.CoverAspect)
                                                        .heroPosterAnchor(heroState, movie.id, slot = "favorites", artwork = movie.poster, cornerRadius = Theme.Radius.Poster)
                                                        .clip(RoundedCornerShape(Theme.Radius.Poster)),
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
                                                    if (trackingBadge != null) {
                                                        WallpaperText(
                                                            trackingBadge.label,
                                                            style = Theme.Type.Caption,
                                                            color = if (trackingBadge.hasNewUpdate || trackingBadge.unwatchedCount > 0) Theme.Colors.Accent else Theme.Colors.Secondary,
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
                                                        tvBox?.setFavorite(movie, false)
                                                        collectionsStore?.removeMovieFromAll(movie.id)
                                                        onUndoNotice?.invoke("已取消收藏「${movie.title}」") {
                                                            tvBox?.setFavorite(movie, true)
                                                        }
                                                    },
                                                    title = movie.title,
                                                )
                                                if (onManageMovieCollections != null) {
                                                    Box(
                                                        Modifier.heightIn(min = 44.dp)
                                                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                                                            .background(Theme.Colors.AccentSurface.copy(alpha = 0.55f))
                                                            .hapticClickable { onManageMovieCollections(movie) }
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
                                bottom = bottomPadding,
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
                                )
                            } else {
                                item(key = "library-offline-empty", contentType = "offline", span = { GridItemSpan(maxLineSpan) }) {
                                    ScrollGlassContainer(Modifier.fillMaxWidth(), motion = scrollMotion) {
                                        Column(
                                            Modifier.fillMaxWidth().heightIn(min = Theme.ScrollGlass.MinHeight).padding(Theme.Space.XXLarge),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.Center,
                                        ) {
                                            WallpaperText("暂无离线缓存", style = Theme.Type.Label, color = Theme.Colors.Secondary)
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

    // 多选模式底部浮动批量操作条：支持批量加入收藏与批量删除（5 秒一键撤销全部恢复）。
    AnimatedVisibility(
        visible = showBatchDock,
        modifier = Modifier.align(Alignment.BottomCenter)
            .padding(horizontal = horizontalInset)
            .padding(bottom = bottomPadding + Theme.Space.Small),
        enter = fadeIn(AppleMotion.floatSnappy(reducedMotion)) +
            slideInVertically(AppleMotion.offsetSnappy(reducedMotion)) { it / 2 },
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) +
            slideOutVertically(AppleMotion.offsetSnappy(reducedMotion)) { it / 2 },
    ) {
        val count = selectedHistoryIds.size
        val dockShape = RoundedCornerShape(Theme.Radius.Pill)
        AmbientGlassSurface(
            modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth(),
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
                                targetIds.forEach { id ->
                                    val targetMovie = repository.getMovie(id)
                                    if (targetMovie != null) {
                                        tvBox.setFavorite(targetMovie, true)
                                        added++
                                    }
                                }
                                selectedHistoryIds.clear()
                                editing = false
                                if (added > 0) onNotice?.invoke("已将 $added 部影片加入收藏")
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
                        .background(Theme.Colors.Danger.copy(alpha = 0.88f))
                        .hapticClickable {
                            val targetIds = selectedHistoryIds.toList()
                            val removedRecords = targetIds.mapNotNull { historyByMovieId[it] }
                            removedRecords.forEach { rec ->
                                onHistoryDeleted?.invoke(rec.movieId)
                                repository.deleteHistory(rec.movieId)
                            }
                            selectedHistoryIds.clear()
                            editing = false
                            if (removedRecords.isNotEmpty()) {
                                val removedCount = removedRecords.size
                                onUndoNotice?.invoke("已移除 $removedCount 条观看记录") {
                                    removedRecords.forEach { rec -> repository.saveHistory(rec) }
                                }
                            }
                        }
                        .padding(horizontal = Theme.Space.Large),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText("删除 ($count)", style = Theme.Type.Label, color = Theme.Colors.OnMedia, maxLines = 1)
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
    onOpen: () -> Unit,
    onManageCollections: (() -> Unit)?,
) {
    val shape = RoundedCornerShape(16.dp)
    val feedback = LocalInteractionHaptics.current
    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
    ) {
        Box(
            Modifier.fillMaxWidth()
                .aspectRatio(Theme.Size.CoverAspect)
                .heroPosterAnchor(heroState, movie.id, slot = "favorites", artwork = movie.poster, cornerRadius = 16.dp)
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
                Modifier.fillMaxSize(),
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
            val topBadgeText = when {
                trackingBadge != null && trackingBadge.hasNewUpdate && trackingBadge.unwatchedCount > 0 -> "+${trackingBadge.unwatchedCount}集"
                trackingBadge != null && trackingBadge.hasNewUpdate -> "新更"
                trackingBadge != null && trackingBadge.unwatchedCount > 0 -> "未看${trackingBadge.unwatchedCount}"
                else -> null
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
    NavLiquidGlass(
        selectedIndex = selectedIndex,
        itemCount = LibrarySection.entries.size,
        modifier = barWidth.fillMaxWidth().height(54.dp)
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
                val text = when (item) {
                    LibrarySection.HISTORY -> if (historyCount > 0) "${item.shortLabel} $historyCount" else item.shortLabel
                    LibrarySection.FAVORITES -> if (favoriteCount > 0) "${item.shortLabel} $favoriteCount" else item.shortLabel
                    LibrarySection.OFFLINE -> formatOfflineTabLabel(offlineCount, activeDownloads)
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
