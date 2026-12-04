package com.moying.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Calendar

internal enum class LibrarySection(val label: String) {
    HISTORY("观看历史"),
    FAVORITES("我的收藏"),
    OFFLINE("离线缓存"),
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

/** 统一片库中心：整合观看历史（时间分组+紧凑卡片+左滑删除）、我的收藏与离线缓存，单手底栏一键直达。 */
@Composable
internal fun HistoryScreen(
    repository: MovieRepository,
    onOpenMovie: (Movie, WatchHistory?) -> Unit,
    bottomPadding: Dp = Theme.Space.Page,
    listState: LazyGridState = rememberLazyGridState(),
    returnOrder: List<String>? = null,
    offlineCache: OfflineCacheManager? = null,
    onOpenOfflineEpisode: ((movieId: String, routeId: String, episode: Int) -> Unit)? = null,
    heroState: HeroTransitionState? = null,
) {
    val tvBox = repository as? TvBoxMovieRepository
    var section by rememberSaveable { mutableStateOf(LibrarySection.HISTORY) }
    var editing by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    val history = if (returnOrder == null) repository.history else remember(repository, returnOrder) {
        derivedStateOf {
            val remaining = repository.history.associateByTo(LinkedHashMap()) { it.movieId }
            returnOrder.mapNotNull { remaining.remove(it) } + remaining.values
        }
    }.value
    val favorites = tvBox?.favorites.orEmpty()
    val offlineCount = offlineCache?.state?.completedCount ?: 0
    val scrollMotion = rememberScrollGlassMotion()
    val deferNewPosters by remember(listState) { derivedStateOf { listState.isScrollInProgress } }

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
    val groupedHistory = remember(history, todayStartMillis, weekStartMillis) {
        val pairs = history.mapNotNull { record -> repository.getMovie(record.movieId)?.let { it to record } }
        HistoryDateBucket.entries.mapNotNull { bucket ->
            val items = pairs.filter { (_, rec) -> historyBucketFor(rec.watchedAt, todayStartMillis, weekStartMillis) == bucket }
            if (items.isEmpty()) null else bucket to items
        }
    }

    val reducedMotion = LocalReducedMotion.current
    val collapseThresholdPx = with(LocalDensity.current) { 74.dp.toPx() }
    val headerCollapsed by remember(listState, collapseThresholdPx) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > collapseThresholdPx
        }
    }

    Box(Modifier.fillMaxSize()) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(Theme.Layout.HistoryCardMinWidth),
        Modifier.fillMaxSize().nestedScroll(scrollMotion.connection),
        state = listState,
        contentPadding = PaddingValues(start = Theme.ScrollGlass.PageInset, end = Theme.ScrollGlass.PageInset, top = Theme.ScrollGlass.PageInset, bottom = bottomPadding),
        horizontalArrangement = Arrangement.spacedBy(Theme.ScrollGlass.ItemSpacing),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
    ) {
        item(key = "library-heading", contentType = "heading", span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    AppText("片库", style = Theme.Type.PageTitle, modifier = Modifier.weight(Theme.Size.Weight))
                    if (section == LibrarySection.HISTORY && history.isNotEmpty()) {
                        RollingNumericText(
                            value = history.size,
                            suffix = " 部",
                            style = Theme.Type.NumericCaption,
                            color = Theme.Colors.Muted,
                            modifier = Modifier.padding(end = Theme.Space.Small),
                        )
                        AmbientGlassSurface(shape = RoundedCornerShape(Theme.Radius.Pill)) {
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
                LibrarySectionSwitcher(
                    selected = section,
                    historyCount = history.size,
                    favoriteCount = favorites.size,
                    offlineCount = offlineCount,
                    onSelect = {
                        section = it
                        editing = false
                    },
                )
            }
        }

        when (section) {
            LibrarySection.HISTORY -> {
                if (editing && history.isNotEmpty()) {
                    item(key = "history-management", contentType = "management", span = { GridItemSpan(maxLineSpan) }) {
                        ScrollGlassContainer(Modifier.fillMaxWidth(), motion = scrollMotion) {
                            Row(Modifier.fillMaxWidth().padding(Theme.ScrollGlass.ContentPadding), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                WallpaperText("单条记录可直接左滑删除", color = Theme.Colors.Secondary)
                                Box(Modifier.height(Theme.Size.Touch).hapticClickable { confirmClear = true }, contentAlignment = Alignment.Center) {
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
                            loadingDeferred = deferNewPosters,
                            compact = true,
                            editing = editing,
                            heroState = heroState,
                            onOpen = { onOpenMovie(movie, record) },
                            onDelete = { repository.deleteHistory(movie.id) },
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

            LibrarySection.FAVORITES -> {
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
                    items(favorites, key = { "fav-${it.id}" }, contentType = { "favorite-card" }) { movie ->
                        AmbientGlassSurface(
                            Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(Theme.Radius.Card),
                            style = CatalogGlassStyle.SCROLL,
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(Theme.Space.Medium),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                            ) {
                                Row(
                                    Modifier.weight(Theme.Size.Weight)
                                        .clip(RoundedCornerShape(Theme.Radius.Control))
                                        .hapticClickable { onOpenMovie(movie, repository.history.find { it.movieId == movie.id }) },
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                                ) {
                                    AssetImage(
                                        movie.poster, movie.title,
                                        Modifier.width(Theme.ScrollGlass.CompactPosterWidth)
                                            .aspectRatio(Theme.Size.CoverAspect)
                                            .heroPosterAnchor(heroState, movie.id)
                                            .clip(RoundedCornerShape(Theme.Radius.Poster)),
                                        loadingDeferred = deferNewPosters,
                                    )
                                    Column(Modifier.weight(Theme.Size.Weight), verticalArrangement = Arrangement.spacedBy(Theme.Space.Tiny)) {
                                        WallpaperText(movie.title, style = Theme.Type.Label, maxLines = 2)
                                        val details = listOf(movie.year, movie.region, movie.genres)
                                            .filter { it.isNotBlank() }.joinToString(" · ")
                                        if (details.isNotBlank()) {
                                            WallpaperText(details, style = Theme.Type.Micro, color = Theme.Colors.Muted, maxLines = 1)
                                        }
                                        if (movie.status.isNotBlank()) {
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

            LibrarySection.OFFLINE -> {
                item(key = "library-offline-content", contentType = "offline", span = { GridItemSpan(maxLineSpan) }) {
                    if (offlineCache != null && onOpenOfflineEpisode != null) {
                        OfflineCacheContent(offlineCache, onOpenEpisode = onOpenOfflineEpisode)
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

    // iOS 风格片库折叠大标题顶栏。
    AnimatedVisibility(
        visible = headerCollapsed,
        modifier = Modifier.align(Alignment.TopCenter).padding(horizontal = Theme.ScrollGlass.PageInset, vertical = Theme.Space.Small),
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
            slideInVertically(AppleMotion.offsetSmooth(reducedMotion)) { -it / 2 },
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) +
            slideOutVertically(AppleMotion.offsetSnappy(reducedMotion)) { -it / 2 },
    ) {
        val pillShape = RoundedCornerShape(Theme.Radius.Pill)
        AmbientGlassSurface(
            Modifier.fillMaxWidth().appleFloatingShadow(pillShape, elevation = 14.dp),
            shape = pillShape,
            tint = Theme.Colors.Surface.copy(alpha = if (Theme.isDark) .78f else .88f),
            lightResponse = false,
            style = CatalogGlassStyle.OSHIN_CONTROL,
        ) {
            Box(Modifier.fillMaxWidth().height(46.dp).padding(horizontal = Theme.Space.Large)) {
                AppText(
                    section.label,
                    style = Theme.Type.Title,
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.Center),
                )
                if (section == LibrarySection.HISTORY && history.isNotEmpty()) {
                    Box(
                        Modifier.align(Alignment.CenterEnd).heightIn(min = 36.dp)
                            .hapticClickable { editing = !editing; confirmClear = false }
                            .padding(horizontal = Theme.Space.Small),
                        contentAlignment = Alignment.Center,
                    ) {
                        AppText(if (editing) "完成" else "管理", style = Theme.Type.Label, color = Theme.Colors.Accent)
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
                repository.clearHistory()
                confirmClear = false
                editing = false
            },
        )
    }
}

@Composable
private fun LibrarySectionSwitcher(
    selected: LibrarySection,
    historyCount: Int,
    favoriteCount: Int,
    offlineCount: Int,
    onSelect: (LibrarySection) -> Unit,
) {
    val feedback = LocalInteractionHaptics.current
    AmbientGlassSurface(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Theme.Radius.Pill),
        lightResponse = false,
        style = CatalogGlassStyle.OSHIN_CONTROL,
    ) {
        Row(
            Modifier.fillMaxWidth().selectableGroup().padding(Theme.Space.XSmall),
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
        ) {
            LibrarySection.entries.forEach { item ->
                val active = item == selected
                val count = when (item) {
                    LibrarySection.HISTORY -> historyCount
                    LibrarySection.FAVORITES -> favoriteCount
                    LibrarySection.OFFLINE -> offlineCount
                }
                val text = if (count > 0) "${item.label.removePrefix("观看").removePrefix("我的").removePrefix("离线")} $count"
                else item.label.removePrefix("观看").removePrefix("我的").removePrefix("离线")
                Box(
                    Modifier.weight(1f).heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(if (active) Theme.Colors.AccentSurface else Color.Transparent)
                        .selectable(active, role = Role.Tab, interactionSource = null, indication = null) {
                            if (!active) feedback.detent()
                            onSelect(item)
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    AppText(
                        text,
                        style = Theme.Type.Label,
                        color = if (active) Theme.Colors.Accent else Theme.Colors.Secondary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
