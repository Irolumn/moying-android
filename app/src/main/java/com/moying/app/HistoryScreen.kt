package com.moying.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
                            items(favorites.sortedByDescending { tvBox?.newEpisodes?.contains(it.id) == true },
                                key = { "fav-${it.id}" }, contentType = { "favorite-card" }) { movie ->
                                ScrollGlassContainer(Modifier.fillMaxWidth(), motion = scrollMotion) {
                                    Row(
                                        Modifier.fillMaxWidth().heightIn(min = Theme.ScrollGlass.CompactHistoryHeight).padding(Theme.Space.Medium),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                                    ) {
                                        Row(
                                            Modifier.weight(Theme.Size.Weight)
                                                .clip(RoundedCornerShape(Theme.Radius.Control))
                                                .hapticClickable { onOpenMovie(movie, historyByMovieId[movie.id]) },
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
                                                if (tvBox?.newEpisodes?.contains(movie.id) == true) {
                                                    val last = historyByMovieId[movie.id]?.episode
                                                    val suffix = if (last == null) "" else " · 看到第 ${last} 集"
                                                    WallpaperText("有新集 · 更新至 ${movie.episodeCount} 集$suffix",
                                                        style = Theme.Type.Caption, color = Theme.Colors.Accent, maxLines = 2)
                                                } else if (movie.status.isNotBlank()) {
                                                    WallpaperText(movie.status, style = Theme.Type.Micro, color = Theme.Colors.Secondary, maxLines = 1)
                                                }
                                            }
                                        }
                                        FavoriteButton(
                                            isFavorite = true,
                                            onClick = { tvBox?.setFavorite(movie, false) },
                                            title = movie.title,
                                        )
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
