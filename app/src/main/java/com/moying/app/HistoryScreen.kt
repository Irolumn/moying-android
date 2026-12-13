package com.moying.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
    onNotice: ((String) -> Unit)? = null,
) {
    val tvBox = repository as? TvBoxMovieRepository
    val scope = rememberCoroutineScope()
    val sectionNavigation = rememberScreenPagerState(sectionPager)
    val section = LibrarySection.entries[sectionPager.currentPage.coerceIn(LibrarySection.entries.indices)]
    var editing by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    LaunchedEffect(section) {
        if (section != LibrarySection.HISTORY) {
            editing = false
            confirmClear = false
        }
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
    LaunchedEffect(history.isEmpty()) {
        if (history.isEmpty()) {
            editing = false
            confirmClear = false
        }
    }
    val favorites = tvBox?.favorites.orEmpty()
    val collectionSnapshot = collectionsStore?.snapshot
    var selectedFavFilter by remember { mutableStateOf("ALL") }
    var creatingCollection by remember { mutableStateOf(false) }
    var renamingCollection by remember { mutableStateOf<CustomCollection?>(null) }
    var collectionDraftName by remember { mutableStateOf("") }
    val customCollections = collectionSnapshot?.collections.orEmpty()
    LaunchedEffect(selectedFavFilter, customCollections) {
        if (selectedFavFilter.startsWith("COL:") && customCollections.none { it.id == selectedFavFilter.removePrefix("COL:") }) {
            selectedFavFilter = "ALL"
        }
    }
    val offlineCount = offlineCache?.state?.completedCount ?: 0
    val scrollMotion = rememberScrollGlassMotion()
    val deferHistoryPosters by remember(listState) { derivedStateOf { listState.isScrollInProgress } }
    val deferFavoritePosters by remember(favoritesGridState) { derivedStateOf { favoritesGridState.isScrollInProgress } }

    val (todayStartMillis, weekStartMillis) = remember(history.size) {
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
    val compactLandscapeHeader = windowLayout.useTabletSideRail
    val horizontalInset = if (windowLayout.isWide) Theme.Space.XXLarge else Theme.ScrollGlass.PageInset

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
                    Box(Modifier.align(Alignment.Center).widthIn(max = 440.dp)) {
                        LibrarySectionSwitcher(
                            selectedIndex = section.ordinal,
                            historyCount = history.size,
                            favoriteCount = favorites.size,
                            offlineCount = offlineCount,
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
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppText("片库", style = Theme.Type.PageTitle, modifier = Modifier.weight(Theme.Size.Weight))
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
            }
            CompositionLocalProvider(LocalGlassTuning provides effectiveTuning) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    LibrarySectionSwitcher(
                        selectedIndex = section.ordinal,
                        historyCount = history.size,
                        favoriteCount = favorites.size,
                        offlineCount = offlineCount,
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
                            bottom = bottomPadding,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(Theme.ScrollGlass.ItemSpacing),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                    ) {
                        if (watchReport != null && onOpenWatchReport != null) {
                            item(key = "history-watch-stats", contentType = "watch-stats", span = { GridItemSpan(maxLineSpan) }) {
                                WatchStatsSummaryCard(watchReport, scrollMotion, onOpenWatchReport)
                            }
                        }
                        if (editing && history.isNotEmpty()) {
                            item(key = "history-management", contentType = "management", span = { GridItemSpan(maxLineSpan) }) {
                                ScrollGlassContainer(Modifier.fillMaxWidth(), motion = scrollMotion) {
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = 76.dp).padding(Theme.Space.Large),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                                    ) {
                                        Column(Modifier.weight(Theme.Size.Weight), verticalArrangement = Arrangement.spacedBy(Theme.Space.Tiny)) {
                                            WallpaperText("管理观看记录", style = Theme.Type.Label, color = Theme.Colors.Text)
                                            WallpaperText("点击右侧删除图标移除单条记录", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                                        }
                                        Box(
                                            Modifier.heightIn(min = 38.dp)
                                                .clip(RoundedCornerShape(Theme.Radius.Pill))
                                                .background(Theme.Colors.BatteryLow.copy(alpha = .16f))
                                                .hapticClickable { confirmClear = true }
                                                .padding(horizontal = Theme.Space.Large),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            AppText("清空全部", style = Theme.Type.Label, color = Theme.Colors.BatteryLow)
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
                                PlaybackHistoryGlassContainer(
                                    movie = movie,
                                    record = record,
                                    motion = scrollMotion,
                                    loadingDeferred = deferHistoryPosters,
                                    compact = true,
                                    editing = editing,
                                    heroState = heroState,
                                    allowSwipeToDelete = false,
                                    onOpen = { onOpenMovie(movie, record) },
                                    onDelete = {
                                        onHistoryDeleted?.invoke(movie.id)
                                        repository.deleteHistory(movie.id)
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
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(Theme.Layout.HistoryCardMinWidth),
                        Modifier.fillMaxSize().nestedScroll(scrollMotion.connection),
                        state = favoritesGridState,
                        contentPadding = PaddingValues(
                            start = horizontalInset,
                            end = horizontalInset,
                            top = Theme.Space.Small,
                            bottom = bottomPadding,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(Theme.ScrollGlass.ItemSpacing),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                    ) {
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
                            if (tvBox != null) item(key = "check-favorites", span = { GridItemSpan(maxLineSpan) }) {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    WallpaperText(tvBox.favoriteCheckMessage.ifBlank { "收藏追剧" },
                                        modifier = Modifier.weight(1f), style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 2)
                                    AppText(if (tvBox.checkingFavorites) "检查中…" else "检查新集",
                                        style = Theme.Type.Label, color = Theme.Colors.Accent,
                                        modifier = Modifier.hapticClickable(enabled = !tvBox.checkingFavorites) {
                                            scope.launch { tvBox.refreshFavorites(automatic = false) }
                                        }.padding(12.dp))
                                }
                            }
                            if (collectionsStore != null) {
                                item(key = "favorites-filter-bar", contentType = "filter-bar", span = { GridItemSpan(maxLineSpan) }) {
                                    val updatedCount = favorites.count { tvBox?.newEpisodes?.contains(it.id) == true }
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
                                                collectionDraftName = ""
                                                creatingCollection = true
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
                                                AppText("重命名", style = Theme.Type.Caption, color = Theme.Colors.Accent, modifier = Modifier.hapticClickable {
                                                    collectionDraftName = activeCol.name
                                                    renamingCollection = activeCol
                                                }.padding(horizontal = 8.dp, vertical = 6.dp))
                                                AppText("删除", style = Theme.Type.Caption, color = Theme.Colors.BatteryLow, modifier = Modifier.hapticClickable {
                                                    collectionsStore.deleteCollection(activeCol.id)
                                                    selectedFavFilter = "ALL"
                                                    onNotice?.invoke("已删除收藏夹「${activeCol.name}」")
                                                }.padding(horizontal = 8.dp, vertical = 6.dp))
                                            }
                                        }
                                    }
                                }
                            }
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
                                            WallpaperText("可在影片卡片点「分组」将其加入此分组或收藏夹。", style = Theme.Type.Caption, color = Theme.Colors.Muted)
                                        }
                                    }
                                }
                            }
                            items(displayedFavorites,
                                key = { "fav-${it.id}" }, contentType = { "favorite-card" }) { movie ->
                                val rec = historyByMovieId[movie.id]
                                val highestEp = tvBox?.journal?.highestEpisode(movie.id) ?: 0
                                val hasNew = tvBox?.newEpisodes?.contains(movie.id) == true
                                val trackingBadge = computeSeriesTrackingBadge(movie, rec, highestEp, hasNew)
                                val statusGroup = collectionsStore?.effectiveStatus(movie, rec, highestEp)
                                val movieFolders = collectionsStore?.collectionsContaining(movie.id).orEmpty()
                                ScrollGlassContainer(Modifier.fillMaxWidth(), motion = scrollMotion) {
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = Theme.ScrollGlass.CompactHistoryHeight).padding(Theme.Space.Medium),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                                    ) {
                                        Row(
                                            Modifier.weight(Theme.Size.Weight)
                                                .clip(RoundedCornerShape(Theme.Radius.Control))
                                                .hapticClickable { onOpenMovie(movie, rec) },
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                                        ) {
                                            AssetImage(
                                                movie.poster, movie.title,
                                                Modifier.width(Theme.ScrollGlass.CompactPosterWidth)
                                                    .aspectRatio(Theme.Size.CoverAspect)
                                                    .heroPosterAnchor(heroState, movie.id)
                                                    .clip(RoundedCornerShape(Theme.Radius.Poster)),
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
                                            verticalArrangement = Arrangement.spacedBy(2.dp),
                                        ) {
                                            FavoriteButton(
                                                isFavorite = true,
                                                onClick = { tvBox?.setFavorite(movie, false) },
                                                title = movie.title,
                                            )
                                            if (onManageMovieCollections != null) {
                                                AppText(
                                                    "分组",
                                                    style = Theme.Type.Micro,
                                                    color = Theme.Colors.Accent,
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                                                        .hapticClickable { onManageMovieCollections(movie) }
                                                        .padding(horizontal = 8.dp, vertical = 4.dp),
                                                )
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
                            item(key = "library-offline-content", contentType = "offline", span = { GridItemSpan(maxLineSpan) }) {
                                if (offlineCache != null && onOpenOfflineEpisode != null) {
                                    OfflineCacheContent(offlineCache, motion = scrollMotion, onOpenEpisode = onOpenOfflineEpisode)
                                } else {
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

    if ((creatingCollection || renamingCollection != null) && collectionsStore != null) {
        val editingCol = renamingCollection
        val title = if (editingCol != null) "重命名收藏夹" else "新建收藏夹"
        val dialogShape = RoundedCornerShape(28.dp)
        Box(
            Modifier.fillMaxSize()
                .background(Theme.Appearance.PanelScrim)
                .hapticClickable(pressScale = false) {
                    creatingCollection = false
                    renamingCollection = null
                }
                .padding(horizontal = Theme.Space.XXLarge),
            contentAlignment = Alignment.Center,
        ) {
            AmbientGlassSurface(
                Modifier.widthIn(max = 380.dp).fillMaxWidth(),
                shape = dialogShape,
                lightResponse = false,
                style = CatalogGlassStyle.OSHIN_PANEL,
            ) {
                Column(Modifier.padding(Theme.Space.XLarge), verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium)) {
                    AppText(title, style = Theme.Type.Section)
                    val inputShape = RoundedCornerShape(Theme.Radius.Control)
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 46.dp)
                            .clip(inputShape)
                            .background(Theme.Glass.FieldFill)
                            .border(Theme.Space.Hairline, Theme.Colors.Border, inputShape)
                            .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (collectionDraftName.isEmpty()) {
                            AppText("输入收藏夹名称（如：经典必看）", style = Theme.Type.Caption, color = Theme.Colors.Muted)
                        }
                        BasicTextField(
                            value = collectionDraftName,
                            onValueChange = { collectionDraftName = it.take(LibraryCollectionsLogic.MaxCollectionNameLength) },
                            singleLine = true,
                            textStyle = Theme.Type.Body.copy(color = Theme.Colors.Text),
                            cursorBrush = SolidColor(Theme.Colors.Accent),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        ActionButton("取消", {
                            creatingCollection = false
                            renamingCollection = null
                        }, Modifier.weight(1f), primary = false)
                        ActionButton(if (editingCol != null) "保存" else "创建", {
                            if (editingCol != null) {
                                if (collectionsStore.renameCollection(editingCol.id, collectionDraftName)) {
                                    onNotice?.invoke("已重命名为「${collectionDraftName.trim()}」")
                                    renamingCollection = null
                                } else {
                                    onNotice?.invoke("名称无效或已存在")
                                }
                            } else {
                                val created = collectionsStore.createCollection(collectionDraftName)
                                if (created != null) {
                                    selectedFavFilter = "COL:${created.id}"
                                    onNotice?.invoke("已创建收藏夹「${created.name}」")
                                    creatingCollection = false
                                } else {
                                    onNotice?.invoke("名称无效或已存在")
                                }
                            }
                        }, Modifier.weight(1f), enabled = collectionDraftName.isNotBlank())
                    }
                }
            }
        }
    }
}

/** 与底部导航栏同源的液态玻璃三段切换栏：支持点击弹簧联动、跟手横拖折射透镜与图标/文字连续过渡。 */
@Composable
private fun LibrarySectionSwitcher(
    selectedIndex: Int,
    historyCount: Int,
    favoriteCount: Int,
    offlineCount: Int,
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
        modifier = barWidth.fillMaxWidth().height(52.dp)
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
                val count = when (item) {
                    LibrarySection.HISTORY -> historyCount
                    LibrarySection.FAVORITES -> favoriteCount
                    LibrarySection.OFFLINE -> offlineCount
                }
                val text = if (count > 0) "${item.shortLabel} $count" else item.shortLabel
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
