package com.moying.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.delay

/** 首页只呈现 Main 持有的状态；支持顶部片源名直切、下拉刷新、始终可用的跨源搜和海报长按快捷菜单。 */
@Composable
internal fun HomeScreen(
    repository: MovieRepository,
    state: HomeState,
    onOpenMovie: (Movie, WatchHistory?) -> Unit,
    panels: CapsulePanelState,
    posterGlass: State<GlassTuning>,
    panelGlass: State<GlassTuning>,
    bottomPadding: Dp = Theme.Space.Section,
    heroState: HeroTransitionState? = null,
) {
    val tvBox = repository as? TvBoxMovieRepository
    val feedback = LocalInteractionHaptics.current
    val recent = repository.history.asSequence().mapNotNull { record ->
        repository.getMovie(record.movieId)?.let { it to record }
    }.take(3).toList()
    var showRecent by rememberSaveable { mutableStateOf(false) }
    var quickActionMovie by remember { mutableStateOf<Movie?>(null) }
    val deferNewPosters by remember(state.gridState) { derivedStateOf { state.gridState.isScrollInProgress } }

    // 轻量下拉刷新：仅在列表处于顶部且继续下拉时激活。
    val density = LocalDensity.current
    val refreshTriggerPx = with(density) { 72.dp.toPx() }
    val refreshMaxPx = with(density) { 104.dp.toPx() }
    var pullDistance by remember { mutableFloatStateOf(0f) }
    var pullArmed by remember { mutableStateOf(false) }
    val pullConnection = remember(state, refreshTriggerPx, refreshMaxPx, feedback) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && pullDistance > 0f && available.y < 0f) {
                    val consumed = maxOf(available.y, -pullDistance)
                    pullDistance = (pullDistance + consumed).coerceAtLeast(0f)
                    pullArmed = pullDistance >= refreshTriggerPx
                    return Offset(0f, consumed)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 0f && !state.loading &&
                    state.gridState.firstVisibleItemIndex == 0 && state.gridState.firstVisibleItemScrollOffset == 0
                ) {
                    val next = (pullDistance + available.y * .45f).coerceAtMost(refreshMaxPx)
                    if (!pullArmed && next >= refreshTriggerPx) feedback.detent()
                    pullDistance = next
                    pullArmed = next >= refreshTriggerPx
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (pullDistance >= refreshTriggerPx && !state.loading) {
                    feedback.confirm()
                    state.refresh()
                }
                pullDistance = 0f
                pullArmed = false
                return Velocity.Zero
            }
        }
    }
    val pullIndicatorOffset by animateFloatAsState(
        if (pullDistance > 4f) pullDistance else 0f,
        spring(dampingRatio = .78f, stiffness = 420f),
        label = "home-pull-refresh",
    )

    val windowLayout = LocalWindowLayout.current
    val deviceTouch = LocalViewConfiguration.current
    val minimumDrag = with(density) { 4.dp.toPx() }
    val gridTouch = remember(deviceTouch, minimumDrag) {
        object : ViewConfiguration by deviceTouch {
            override val touchSlop = minOf(deviceTouch.touchSlop, maxOf(minimumDrag, deviceTouch.touchSlop * .60f))
        }
    }
    val currentSourceName = tvBox?.sources?.find { it.id == state.sourceId }?.name ?: "片源"
    val canSearchOtherSources = tvBox != null && state.query.isNotBlank() && tvBox.sources.any { it.id != state.sourceId }
    val reducedMotion = LocalReducedMotion.current
    val collapseThresholdPx = with(density) { 82.dp.toPx() }
    val headerCollapsed by remember(state.gridState, collapseThresholdPx) {
        derivedStateOf {
            state.gridState.firstVisibleItemIndex > 0 || state.gridState.firstVisibleItemScrollOffset > collapseThresholdPx
        }
    }

    CompositionLocalProvider(LocalViewConfiguration provides gridTouch) {
    BoxWithConstraints(Modifier.fillMaxSize().nestedScroll(pullConnection)) {
    val columns = (maxWidth.value / Theme.Layout.PosterColumnStep.value).toInt()
        .coerceIn(Theme.Layout.PosterColumnsMin, Theme.Layout.PosterColumnsMax)
    val horizontalPadding = if (windowLayout.isWide) Theme.Space.XXLarge else Theme.Space.Page

    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = state.gridState,
        modifier = Modifier.fillMaxSize().graphicsLayer { translationY = pullIndicatorOffset * .35f },
        contentPadding = PaddingValues(start = horizontalPadding, end = horizontalPadding, bottom = bottomPadding),
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Page),
    ) {
        item(key = "home-header", contentType = "header", span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Row(
                    Modifier.fillMaxWidth().padding(top = Theme.Space.Page),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        BrandIcon(Modifier.size(Theme.Size.Badge))
                        AppText("墨映", style = Theme.Type.Brand)
                    }
                    CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                        AmbientGlassSurface(Modifier.capsuleAnchor(panels, HomePanel.SOURCES), shape = RoundedCornerShape(Theme.Radius.Pill),
                            style = CatalogGlassStyle.OSHIN_CONTROL, pressDeformation = true) {
                            Row(
                                Modifier.height(Theme.Size.Touch).widthIn(max = 132.dp)
                                    .hapticClickable { panels.open(HomePanel.SOURCES) }
                                    .padding(horizontal = Theme.Space.Medium),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                            ) {
                                AppText(currentSourceName, style = Theme.Type.Label, color = Theme.Colors.Text, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                                AppIcon(Theme.IconPaths.ChevronDown, Modifier.size(14.dp), tint = Theme.Colors.Secondary)
                            }
                        }
                        AmbientGlassSurface(Modifier.capsuleAnchor(panels, HomePanel.SEARCH), shape = RoundedCornerShape(Theme.Radius.Pill),
                            style = CatalogGlassStyle.OSHIN_CONTROL, pressDeformation = true) {
                            IconAction("搜索影片", Theme.IconPaths.Search, { panels.open(HomePanel.SEARCH) })
                        }
                        AmbientGlassSurface(Modifier.capsuleAnchor(panels, HomePanel.APPEARANCE), shape = RoundedCornerShape(Theme.Radius.Pill),
                            style = CatalogGlassStyle.OSHIN_CONTROL, pressDeformation = true) {
                            IconAction("外观与设置", Theme.IconPaths.Appearance, { panels.open(HomePanel.APPEARANCE) })
                        }
                    }
                    }
                }
                if (state.importBusy || state.importMessage != null) {
                    WallpaperText(if (state.importBusy) "正在导入片源…" else state.importMessage.orEmpty(), style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.padding(top = Theme.Space.Small))
                }
                if (state.query.isNotBlank()) {
                    Row(Modifier.fillMaxWidth().padding(top = Theme.Space.Medium), verticalAlignment = Alignment.CenterVertically) {
                        WallpaperText("正在搜索 · ${state.query}", style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.weight(Theme.Size.Weight).hapticClickable { panels.open(HomePanel.SEARCH) }, maxLines = Theme.Size.SingleLine)
                        Box(Modifier.heightIn(min = Theme.Size.Touch).hapticClickable { state.setQuery("") }.padding(horizontal = Theme.Space.Medium), contentAlignment = Alignment.Center) {
                            AppText("清空", style = Theme.Type.Label, color = Theme.Colors.Accent)
                        }
                    }
                }
                CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
                    CatalogBrowseHeader(state, Modifier.padding(top = Theme.Space.Large))
                }
                val showRecommendations = state.catalogKey.isRecommendation
                if (recent.isNotEmpty() && showRecommendations && panels.active != HomePanel.SEARCH) {
                    val (resumeMovie, resume) = recent.first()
                    Spacer(Modifier.height(Theme.Space.Page))
                    if (recent.size > 1) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            WallpaperText("继续观看", Modifier.weight(1f), style = Theme.Type.Label, color = Theme.Colors.Text)
                            Box(Modifier.heightIn(min = Theme.Size.Touch).hapticClickable { showRecent = !showRecent }
                                .padding(horizontal = Theme.Space.Small), contentAlignment = Alignment.Center) {
                                WallpaperText(if (showRecent) "收起" else "最近观看", style = Theme.Type.Label, color = Theme.Colors.Accent)
                            }
                        }
                    }
                    PlaybackHistoryGlassContainer(
                        movie = resumeMovie,
                        record = resume,
                        loadingDeferred = deferNewPosters,
                        label = if (recent.size == 1) "继续观看" else null,
                        heroState = heroState,
                        onOpen = { onOpenMovie(resumeMovie, resume) },
                    )
                    if (showRecent && recent.size > 1) {
                        Spacer(Modifier.height(Theme.Space.Small))
                        ScrollGlassContainer {
                            Column {
                                recent.drop(1).forEach { (movie, record) ->
                                    Row(Modifier.fillMaxWidth().heightIn(min = Theme.Size.Touch)
                                        .hapticClickable { onOpenMovie(movie, record) }
                                        .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small),
                                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) {
                                            WallpaperText(movie.title, style = Theme.Type.Label, color = Theme.Colors.Text, maxLines = 1)
                                            WallpaperText("${episodeLabel(movie, record.episode)} · 已看 ${formatTime(record.positionMillis)}",
                                                style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                                        }
                                        AppIcon(Theme.IconPaths.Play, Modifier.size(Theme.Size.SmallIcon), tint = Theme.Colors.Secondary)
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(Theme.Space.Section))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                    SectionTitle(
                        when {
                            state.query.isNotBlank() -> "搜索结果"
                            showRecommendations -> "为你推荐"
                            state.category == CatalogRecommend -> "筛选结果"
                            else -> state.catalog.channels.firstOrNull { it.id == state.category }?.label ?: "片库"
                        },
                        if (state.query.isNotBlank() && state.crossSourceTotal == 0) "${state.movies.size} 部" else null,
                        Modifier.weight(Theme.Size.Weight),
                    )
                    if (canSearchOtherSources && !state.crossSourceRunning && state.crossSourceTotal == 0) {
                        CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
                            AmbientGlassSurface(
                                shape = RoundedCornerShape(Theme.Radius.Pill),
                                style = CatalogGlassStyle.OSHIN_CONTROL,
                            ) {
                                Box(
                                    Modifier.heightIn(min = 36.dp)
                                        .hapticClickable { tvBox?.let(state::searchOtherSources) }
                                        .padding(horizontal = Theme.Space.Medium),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    AppText("搜其他源", style = Theme.Type.Caption, color = Theme.Colors.Accent)
                                }
                            }
                        }
                    }
                    if (state.canReplaceRecommendations) {
                        Box(
                            Modifier.heightIn(min = Theme.Size.Touch)
                                .hapticClickable(enabled = !state.loading, onClick = state::replaceRecommendations)
                                .padding(horizontal = Theme.Space.XSmall),
                            contentAlignment = Alignment.Center,
                        ) {
                            AppText(
                                if (state.loading && state.replacingRecommendations) "加载中" else "换一批",
                                style = Theme.Type.Label,
                                color = if (state.loading) Theme.Colors.Muted else Theme.Colors.Accent,
                                maxLines = Theme.Size.SingleLine,
                            )
                        }
                    }
                }
            }
        }
        if (state.loading && state.movies.isEmpty()) {
            items(columns * 2, key = { "skeleton-$it" }, contentType = { "skeleton" }) {
                PosterSkeletonCard()
            }
        } else {
            itemsIndexed(state.movies, key = { _, movie -> movie.id }, contentType = { _, _ -> "movie" }) { index, movie ->
                val enterOnce = remember(state.catalogKey, movie.id) { state.markRecommendationShown(movie.id) && !deferNewPosters }
                CompositionLocalProvider(LocalGlassTuning provides posterGlass) {
                    PlaygroundMovieCard(
                        movie = movie,
                        loadingDeferred = deferNewPosters,
                        animateEntrance = enterOnce,
                        staggerIndex = index,
                        heroState = heroState,
                        isFavorite = tvBox?.isFavorite(movie.id) == true,
                        onLongClick = { quickActionMovie = movie },
                    ) {
                        onOpenMovie(movie, repository.history.find { it.movieId == movie.id })
                    }
                }
            }
        }
        if (tvBox != null && state.crossSourceTotal > 0) {
            item(key = "cross-source-status", span = { GridItemSpan(maxLineSpan) }) {
                CrossSourceSearchStatus(state) { state.searchOtherSources(tvBox) }
            }
            items(
                state.crossSourceMatches,
                key = { "cross-source:${it.source.id}:${it.movie.id}" },
                span = { GridItemSpan(maxLineSpan) },
                contentType = { "search-candidate" },
            ) { (source, movie) ->
                CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
                    SearchCandidateRow(movie.title, source.name) {
                        onOpenMovie(movie, repository.history.find { it.movieId == movie.id })
                    }
                }
            }
        }
        item(key = "home-footer", contentType = "footer", span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth().padding(vertical = Theme.Space.Section), contentAlignment = Alignment.Center) {
                if (state.loadError != null) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium)) {
                    WallpaperText(state.loadError.orEmpty(), style = Theme.Type.Caption, color = Theme.Colors.Muted)
                    ActionButton("点击重试", state::retryLoad, primary = false)
                } else if (state.loading || (state.movies.isEmpty() && state.hasMore)) {
                    WallpaperText("加载中…", style = Theme.Type.Caption, color = Theme.Colors.Muted)
                } else if (state.movies.isEmpty() && state.crossSourceTotal == 0) {
                    val searchOtherSources = if (tvBox != null && state.query.isNotBlank() &&
                        tvBox.sources.any { it.id != state.sourceId }
                    ) {
                        { state.searchOtherSources(tvBox) }
                    } else null
                    CatalogEmptyState(state, searchOtherSources)
                }
            }
            if (state.hasMore && !state.loading && state.loadError == null) {
                LaunchedEffect(state.catalogKey, state.loadedPage) {
                    delay(Theme.Motion.FadeMillis.toLong())
                    state.nextPage()
                }
            }
        }
    }

    // iOS 风格滚动折叠大标题顶栏：大标题滑出视口后浮现精致的悬浮玻璃紧凑顶栏。
    AnimatedVisibility(
        visible = headerCollapsed && panels.active == null,
        modifier = Modifier.align(Alignment.TopCenter).padding(horizontal = horizontalPadding, vertical = Theme.Space.Small),
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
            slideInVertically(AppleMotion.offsetSmooth(reducedMotion)) { -it / 2 },
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) +
            slideOutVertically(AppleMotion.offsetSnappy(reducedMotion)) { -it / 2 },
    ) {
        CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
            val pillShape = RoundedCornerShape(Theme.Radius.Pill)
            AmbientGlassSurface(
                Modifier.fillMaxWidth().appleFloatingShadow(pillShape, elevation = 14.dp),
                shape = pillShape,
                tint = Theme.Colors.Surface.copy(alpha = if (Theme.isDark) .78f else .88f),
                lightResponse = false,
                style = CatalogGlassStyle.OSHIN_CONTROL,
            ) {
                Box(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = Theme.Space.Medium)) {
                    Row(
                        Modifier.align(Alignment.CenterStart).hapticClickable { panels.open(HomePanel.SOURCES) },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                    ) {
                        BrandIcon(Modifier.size(22.dp))
                        AppText(currentSourceName, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 1)
                    }
                    AppText(
                        if (state.query.isNotBlank()) state.query else "墨映",
                        style = Theme.Type.Title,
                        maxLines = 1,
                        modifier = Modifier.align(Alignment.Center),
                    )
                    Row(Modifier.align(Alignment.CenterEnd), verticalAlignment = Alignment.CenterVertically) {
                        IconAction("搜索影片", Theme.IconPaths.Search, { panels.open(HomePanel.SEARCH) })
                    }
                }
            }
        }
    }

    if (pullIndicatorOffset > 8f) {
        CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
            AmbientGlassSurface(
                Modifier.align(Alignment.TopCenter)
                    .padding(top = Theme.Space.Medium)
                    .graphicsLayer {
                        alpha = (pullIndicatorOffset / refreshTriggerPx).coerceIn(0f, 1f)
                        translationY = (pullIndicatorOffset * .35f - 12f).coerceAtLeast(0f)
                    },
                shape = RoundedCornerShape(Theme.Radius.Pill),
                style = CatalogGlassStyle.OSHIN_CONTROL,
            ) {
                Row(
                    Modifier.padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                ) {
                    AppIcon(Theme.IconPaths.Refresh, Modifier.size(Theme.Size.SmallIcon), tint = if (pullArmed) Theme.Colors.Accent else Theme.Colors.Secondary)
                    AppText(
                        if (pullArmed) "松手刷新" else "下拉刷新",
                        style = Theme.Type.Caption,
                        color = if (pullArmed) Theme.Colors.Accent else Theme.Colors.Secondary,
                    )
                }
            }
        }
    }

    quickActionMovie?.let { target ->
        val fav = tvBox?.isFavorite(target.id) == true
        val shape = RoundedCornerShape(Theme.Appearance.PanelRadius)
        val rim = Brush.verticalGradient(listOf(Theme.Glass.RimLight, Theme.Colors.Border.copy(alpha = .5f), Theme.Glass.RimBottom))
        Dialog(onDismissRequest = { quickActionMovie = null }) {
            Box(
                Modifier.fillMaxWidth()
                    .appleFloatingShadow(shape, elevation = 24.dp)
                    .clip(shape)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Theme.Colors.Surface.copy(alpha = if (Theme.isDark) .93f else .96f),
                                Theme.Colors.Background.copy(alpha = if (Theme.isDark) .96f else .98f),
                            ),
                        ),
                    )
                    .border(Theme.Space.Hairline, rim, shape),
            ) {
                Column(Modifier.padding(Theme.Space.XLarge), verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium)) {
                        AssetImage(
                            target.poster, target.title,
                            Modifier.width(52.dp).aspectRatio(Theme.Size.CoverAspect).clip(RoundedCornerShape(Theme.Radius.Poster)),
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Theme.Space.Tiny)) {
                            AppText(target.title, style = Theme.Type.Section, maxLines = 2)
                            val meta = listOf(target.year, target.genres, target.status).filter { it.isNotBlank() }.joinToString(" · ")
                            if (meta.isNotBlank()) AppText(meta, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 1)
                        }
                    }
                    ActionButton("立即播放", {
                        quickActionMovie = null
                        onOpenMovie(target, repository.history.find { it.movieId == target.id })
                    }, Modifier.fillMaxWidth())
                    if (tvBox != null) {
                        ActionButton(if (fav) "取消收藏" else "加入收藏", {
                            tvBox.setFavorite(target, !fav)
                            quickActionMovie = null
                        }, Modifier.fillMaxWidth(), primary = false)
                        if (tvBox.sources.any { it.id != state.sourceId }) {
                            ActionButton("在其他片源搜索《${target.title}》", {
                                quickActionMovie = null
                                state.recordSearchHistory(target.title)
                                state.setQuery(target.title)
                                state.searchOtherSources(tvBox)
                            }, Modifier.fillMaxWidth(), primary = false)
                        }
                    }
                }
            }
        }
    }
    }
    }
}
