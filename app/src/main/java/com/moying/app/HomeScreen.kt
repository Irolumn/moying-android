package com.moying.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
    onQuickActionMovie: ((Movie) -> Unit)? = null,
    cinemaHome: Boolean = false,
    onDetails: ((Movie) -> Unit)? = null,
    recommendationFeedback: RecommendationFeedbackStore? = null,
) {
    fun inspect(film: Movie, history: WatchHistory?) {
        if (cinemaHome && onDetails != null) onDetails(film) else onOpenMovie(film, history)
    }
    val tvBox = repository as? TvBoxMovieRepository
    val feedback = LocalInteractionHaptics.current
    val historyByMovieId by remember(repository) {
        derivedStateOf { repository.history.associateBy { it.movieId } }
    }
    val recent by remember(repository) {
        derivedStateOf {
            repository.history.asSequence().mapNotNull { record ->
                repository.getMovie(record.movieId)?.let { it to record }
            }.take(3).toList()
        }
    }
    var showRecent by rememberSaveable { mutableStateOf(false) }
    var recommendationMode by rememberSaveable { mutableStateOf(RecommendationMode.FOR_YOU) }
    var similarAnchorIndex by rememberSaveable { mutableIntStateOf(0) }
    val feedbackSnapshot = recommendationFeedback?.snapshot ?: RecommendationFeedbackSnapshot()
    val active = LocalPageActive.current && LocalWindowInfo.current.isWindowFocused
    val sources = tvBox?.sources.orEmpty()
    val showMultiSource = remember(sources, state.sourceId) {
        val current = sources.firstOrNull { it.id == state.sourceId && it.canRecommend() }
        current != null && sources.any { it.canRecommend() && it.api != current.api }
    }
    val multiSource = showMultiSource && recommendationFeedback?.multiSource == true
    val feed = rememberHomeFeed(repository, state, recommendationMode, similarAnchorIndex, feedbackSnapshot, active, multiSource)
    val similarAnchor = feed?.anchor
    val displayed = if (state.catalogKey.isRecommendation) feed?.items.orEmpty() else null
    val displayedMovies = remember(displayed, state.movies.toList()) {
        displayed?.map { it.movie } ?: state.movies.toList()
    }
    val ranking = state.catalogKey.isRecommendation && state.movies.isNotEmpty() && feed?.count != state.movies.size
    val sparse = (feed?.sparsePages ?: 0) >= 2
    val mayPrefetch = active && !ranking && !sparse && (displayed == null || displayed.isNotEmpty() || state.movies.isEmpty())
    val deferNewPosters by remember(state.gridState) { derivedStateOf { state.gridState.isScrollInProgress } }

    // 切到「冷门佳片」或「同类推荐」时若当前仅有首屏 1 页（多为当日最新采集），自动静默多拉一页扩充候选池。
    LaunchedEffect(active, recommendationMode, state.catalogKey, state.movies.size, state.hasMore, state.loading, state.loadError) {
        if (active && state.catalogKey.isRecommendation && state.loadedPage == Catalog.FirstPage &&
            (recommendationMode == RecommendationMode.HIDDEN_GEMS || recommendationMode == RecommendationMode.SIMILAR) &&
            state.movies.size in 1..35 &&
            state.hasMore && !state.loading && state.loadError == null
        ) {
            state.nextPage()
        }
    }

    // 静默预加载下一页：滑到距离底部约 6 张海报（约 2 行）时即提前发起请求，逛片库几乎无等待感。
    LaunchedEffect(mayPrefetch, state.gridState, state.catalogKey, state.loadedPage, state.hasMore, state.loading, state.loadError) {
        if (!mayPrefetch || !state.hasMore || state.loading || state.loadError != null) return@LaunchedEffect
        snapshotFlow {
            val info = state.gridState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to info.totalItemsCount
        }.collect { (lastVisible, total) ->
            if (total > 2 && lastVisible >= total - 7 && state.hasMore && !state.loading && state.loadError == null) {
                state.nextPage()
            }
        }
    }

    // 轻量下拉刷新：仅在列表处于顶部且继续下拉时激活。
    val density = LocalDensity.current
    val refreshTriggerPx = with(density) { 72.dp.toPx() }
    val refreshMaxPx = with(density) { 104.dp.toPx() }
    val canPull = LocalPageActive.current && LocalWindowInfo.current.isWindowFocused
    var pullDistance by remember(canPull, state.catalogKey) { mutableFloatStateOf(0f) }
    var pullArmed by remember(canPull, state.catalogKey) { mutableStateOf(false) }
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
    BoxWithConstraints(Modifier.fillMaxSize().pointerInput(canPull, state.catalogKey, refreshTriggerPx, refreshMaxPx) {
        if (!canPull) return@pointerInput
        // 从顶部起手时观察原始位移。系统回弹可能吃掉剩余滚动量，松手也不一定触发 fling。
        // 全程不消费事件，让列表、海报及横向分类独立处理手势。
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (state.loading || state.gridState.canScrollBackward) return@awaitEachGesture
            val slop = viewConfiguration.touchSlop
            var pulling = false
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                    if (change.id != down.id || state.loading || state.gridState.canScrollBackward) break
                    val delta = change.position - down.position
                    if (!pulling) {
                        if (delta.getDistance() <= slop && change.pressed) continue
                        if (delta.y <= slop || delta.y <= kotlin.math.abs(delta.x)) break
                        pulling = true
                    }
                    val distance = ((delta.y - slop) * .45f).coerceIn(0f, refreshMaxPx)
                    if (!pullArmed && distance >= refreshTriggerPx) feedback.detent()
                    pullDistance = distance
                    pullArmed = distance >= refreshTriggerPx
                    if (!change.pressed) {
                        if (change.changedToUp() && pullArmed) {
                            feedback.confirm()
                            state.refresh()
                        }
                        break
                    }
                }
            } finally {
                pullDistance = 0f
                pullArmed = false
            }
        }
    }) {
    val wideContent = maxWidth >= 680.dp
    val columnStep = if (wideContent) 168.dp else Theme.Layout.PosterColumnStep
    val columns = (maxWidth.value / columnStep.value).toInt()
        .coerceIn(Theme.Layout.PosterColumnsMin, Theme.Layout.PosterColumnsMax)
    val horizontalPadding = if (wideContent) Theme.Space.XXLarge else Theme.Space.Page
    val gridGap = if (wideContent) Theme.Space.Large else Theme.Space.Medium

    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = state.gridState,
        modifier = Modifier.fillMaxSize().graphicsLayer { translationY = pullIndicatorOffset * .35f },
        contentPadding = PaddingValues(start = horizontalPadding, end = horizontalPadding, bottom = bottomPadding),
        horizontalArrangement = Arrangement.spacedBy(gridGap),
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
                            style = CatalogGlassStyle.SCROLL, pressDeformation = true, pressTier = JellyPressTier.FULL) {
                            SourceCapsuleLabel(currentSourceName, onClick = { panels.open(HomePanel.SOURCES) })
                        }
                        AmbientGlassSurface(Modifier.capsuleAnchor(panels, HomePanel.SEARCH), shape = RoundedCornerShape(Theme.Radius.Pill),
                            style = CatalogGlassStyle.SCROLL, pressDeformation = true, pressTier = JellyPressTier.FULL) {
                            IconAction("搜索影片", Theme.IconPaths.Search, { panels.open(HomePanel.SEARCH) }, jelly = false)
                        }
                        AmbientGlassSurface(Modifier.capsuleAnchor(panels, HomePanel.APPEARANCE), shape = RoundedCornerShape(Theme.Radius.Pill),
                            style = CatalogGlassStyle.SCROLL, pressDeformation = true, pressTier = JellyPressTier.FULL) {
                            IconAction("外观与设置", Theme.IconPaths.Appearance, { panels.open(HomePanel.APPEARANCE) }, jelly = false)
                        }
                    }
                    }
                }
                if (state.importBusy || state.importMessage != null) {
                    WallpaperText(if (state.importBusy) "正在导入片源…" else state.importMessage.orEmpty(), style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.padding(top = Theme.Space.Small))
                }
                if (state.refreshRequested && state.movies.isNotEmpty()) {
                    WallpaperText(if (state.loading) "正在刷新…" else state.loadError.orEmpty(),
                        style = Theme.Type.Caption, color = Theme.Colors.Secondary,
                        modifier = Modifier.padding(top = Theme.Space.Small))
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
                val spotlight = if (cinemaHome && showRecommendations)
                    displayedMovies.asSequence()
                        .filter { !feedbackSnapshot.isDismissed(it) && (it.poster.isNotBlank() || it.backdrop.isNotBlank()) }
                        .distinctBy { it.id }.take(5).toList() else emptyList()
                if (spotlight.isNotEmpty()) {
                    Spacer(Modifier.height(Theme.Space.Page))
                    val atTop by remember(state.gridState) {
                        derivedStateOf { state.gridState.firstVisibleItemIndex == 0 && state.gridState.firstVisibleItemScrollOffset < 250 }
                    }
                    CinemaSpotlight(spotlight, atTop && !deferNewPosters, wideContent) { film ->
                        inspect(film, historyByMovieId[film.id])
                    }
                }
                if (recent.isNotEmpty() && showRecommendations && panels.active != HomePanel.SEARCH) {
                    val (resumeMovie, resume) = recent.first()
                    Spacer(Modifier.height(Theme.Space.Page))
                    if (spotlight.isNotEmpty() && !wideContent) {
                        CompactResume(resumeMovie, resume) { onOpenMovie(resumeMovie, resume) }
                    } else if (wideContent) {
                        // 平板宽屏双栏影院续播区：固定 236dp 电影横幅高度，不再按 2.1:1 拉伸吞掉整屏，右侧常驻最近观看。
                        val heroHeight = 236.dp
                        if (recent.size > 1) {
                            Row(
                                Modifier.fillMaxWidth().height(heroHeight),
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Large),
                                verticalAlignment = Alignment.Top,
                            ) {
                                CinemaResumeHeroCard(
                                    movie = resumeMovie,
                                    record = resume,
                                    loadingDeferred = deferNewPosters,
                                    heroState = heroState,
                                    hasMoreRecent = false,
                                    showingMoreRecent = false,
                                    onToggleMoreRecent = {},
                                    onOpen = { onOpenMovie(resumeMovie, resume) },
                                    modifier = Modifier.weight(1.45f).fillMaxHeight(),
                                    fixedHeight = heroHeight,
                                )
                                ScrollGlassContainer(Modifier.weight(1f).fillMaxHeight()) {
                                    Column(
                                        Modifier.fillMaxSize().padding(Theme.Space.Large),
                                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                                    ) {
                                        WallpaperText("最近观看", style = Theme.Type.Label, color = Theme.Colors.Secondary)
                                        recent.drop(1).take(3).forEach { (movie, record) ->
                                            Row(
                                                Modifier.fillMaxWidth().weight(1f, fill = false)
                                                    .clip(RoundedCornerShape(14.dp))
                                                    .hapticClickable { onOpenMovie(movie, record) }
                                                    .padding(horizontal = Theme.Space.Small, vertical = Theme.Space.XSmall),
                                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                if (movie.poster.isNotBlank()) {
                                                    AssetImage(
                                                        movie.poster,
                                                        movie.title,
                                                        Modifier.width(36.dp).aspectRatio(Theme.Size.CoverAspect)
                                                            .clip(RoundedCornerShape(Theme.Radius.Poster)),
                                                        loadingDeferred = deferNewPosters,
                                                    )
                                                }
                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    WallpaperText(movie.title, style = Theme.Type.Label, color = Theme.Colors.Text, maxLines = 1)
                                                    WallpaperText(
                                                        "${episodeLabel(movie, record.episode)} · 已看 ${formatTime(record.positionMillis)}",
                                                        style = Theme.Type.Micro,
                                                        color = Theme.Colors.Secondary,
                                                        maxLines = 1,
                                                    )
                                                }
                                                AppIcon(Theme.IconPaths.Play, Modifier.size(Theme.Size.SmallIcon), tint = Theme.Colors.Accent)
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            CinemaResumeHeroCard(
                                movie = resumeMovie,
                                record = resume,
                                loadingDeferred = deferNewPosters,
                                heroState = heroState,
                                hasMoreRecent = false,
                                showingMoreRecent = false,
                                onToggleMoreRecent = {},
                                onOpen = { onOpenMovie(resumeMovie, resume) },
                                modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                                fixedHeight = heroHeight,
                            )
                        }
                    } else {
                        CinemaResumeHeroCard(
                            movie = resumeMovie,
                            record = resume,
                            loadingDeferred = deferNewPosters,
                            heroState = heroState,
                            hasMoreRecent = recent.size > 1,
                            showingMoreRecent = showRecent,
                            onToggleMoreRecent = { showRecent = !showRecent },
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
                                                WallpaperText(movie.title, style = Theme.Type.Label, color = Theme.Colors.Text, maxLines = 2)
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
                }
                Spacer(Modifier.height(Theme.Space.Section))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        SectionTitle(
                            when {
                                state.query.isNotBlank() -> "搜索结果"
                                showRecommendations -> recommendationMode.label
                                state.category == CatalogRecommend -> "筛选结果"
                                else -> state.catalog.channels.firstOrNull { it.id == state.category }?.label ?: "片库"
                            },
                            if (state.query.isNotBlank() && state.crossSourceTotal == 0) "${state.movies.size} 部" else null,
                            Modifier.weight(Theme.Size.Weight),
                        )
                    if (canSearchOtherSources) {
                        CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
                            AmbientGlassSurface(
                                shape = RoundedCornerShape(Theme.Radius.Pill),
                                style = CatalogGlassStyle.SCROLL,
                                pressDeformation = true,
                                pressTier = JellyPressTier.LIGHT,
                            ) {
                                Box(
                                    Modifier.heightIn(min = 40.dp)
                                        .hapticClickable {
                                            if (state.crossSourceTotal > 0) state.resetCrossSourceSearch()
                                            else tvBox?.let(state::searchOtherSources)
                                        }
                                        .padding(horizontal = Theme.Space.Medium),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    AppText(if (state.crossSourceTotal > 0) "仅当前源" else "搜其他源",
                                        style = Theme.Type.Caption, color = Theme.Colors.Accent)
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
                if (showRecommendations && state.movies.isNotEmpty()) {
                    CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
                        Row(
                            Modifier.fillMaxWidth()
                                .padding(top = Theme.Space.Small)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RecommendationMode.entries.forEach { mode ->
                                PlayerChip(
                                    text = mode.label,
                                    selected = recommendationMode == mode,
                                    onClick = { recommendationMode = mode },
                                    glass = true,
                                )
                            }
                        }
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = Theme.Space.XSmall),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        val modeHint = when (recommendationMode) {
                            RecommendationMode.SIMILAR -> when {
                                similarAnchor == null -> recommendationMode.subtitle
                                feed.anchors.isEmpty() -> "与《${similarAnchor.title}》风格相近"
                                feed.favoriteAnchor -> "因为收藏了《${similarAnchor.title}》"
                                else -> "因为看过《${similarAnchor.title}》"
                            }
                            else -> recommendationMode.subtitle
                        }
                        WallpaperText(
                            if (multiSource && state.feed.waitingForUnmetered) "多源推荐仅在非计费网络下加载" else modeHint,
                            style = Theme.Type.Caption,
                            color = Theme.Colors.Secondary,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        if (showMultiSource && recommendationFeedback != null) {
                            CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
                                PlayerChip(
                                    text = if (multiSource) "多源推荐 · 开" else "多源推荐 · 关",
                                    selected = multiSource,
                                    onClick = recommendationFeedback::toggleMultiSource,
                                    glass = true,
                                )
                            }
                        }
                        if (recommendationMode == RecommendationMode.SIMILAR && (feed?.anchors?.size ?: 0) > 1) {
                            AppText(
                                "换一部",
                                style = Theme.Type.Caption,
                                color = Theme.Colors.Accent,
                                modifier = Modifier.hapticClickable { similarAnchorIndex++ }.padding(horizontal = 6.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }
        val showPaginationSkeletons = displayedMovies.isNotEmpty() &&
            state.loadError == null &&
            state.crossSourceTotal == 0 &&
            (state.loading || (state.hasMore && !sparse))
        if (tvBox != null && state.crossSourceTotal > 0) {
            item(key = "cross-source-status", span = { GridItemSpan(maxLineSpan) }) {
                CrossSourceSearchStatus(state) { state.searchOtherSources(tvBox) }
            }
            items(
                state.crossSourceGroups,
                key = { "cross-source:${it.first.movie.id}" },
                span = { GridItemSpan(maxLineSpan) },
                contentType = { "search-candidate" },
            ) { group ->
                CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
                    CrossSourceResult(group) { movie -> inspect(movie, historyByMovieId[movie.id]) }
                }
            }
        } else if ((state.loading || ranking) && displayedMovies.isEmpty()) {
            items(columns * 2, key = { "skeleton-$it" }, contentType = { "skeleton" }) {
                PosterSkeletonCard()
            }
        } else {
            if (displayedMovies.isEmpty() && state.movies.isNotEmpty()) {
                item(key = "recommendation-filtered-empty", contentType = "empty", span = { GridItemSpan(maxLineSpan) }) {
                    ScrollGlassContainer(Modifier.fillMaxWidth()) {
                        Column(
                            Modifier.fillMaxWidth().padding(Theme.Space.XLarge),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            WallpaperText("当前分栏暂无可展示的推荐影片", style = Theme.Type.Label, color = Theme.Colors.Secondary)
                            Row(horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                if (recommendationMode != RecommendationMode.FOR_YOU) {
                                    ActionButton("回到猜你喜欢", { recommendationMode = RecommendationMode.FOR_YOU }, primary = false)
                                }
                                if (state.hasMore && state.loadError == null) {
                                    ActionButton("再找一页", state::nextPage, primary = false)
                                }
                                if (recommendationFeedback != null && feedbackSnapshot.dismissedCount > 0) {
                                    ActionButton("清空不感兴趣", { recommendationFeedback.clearAll() }, primary = false)
                                }
                            }
                        }
                    }
                }
            }
            itemsIndexed(displayedMovies, key = { _, movie -> movie.id }, contentType = { _, _ -> "movie" }) { index, movie ->
                val enterOnce = remember(state.catalogKey, movie.id) { state.markRecommendationShown(movie.id) && !deferNewPosters }
                CompositionLocalProvider(LocalGlassTuning provides posterGlass) {
                    PlaygroundMovieCard(
                        movie = movie,
                        loadingDeferred = deferNewPosters,
                        animateEntrance = enterOnce,
                        staggerIndex = index,
                        heroState = heroState,
                        isFavorite = tvBox?.isFavorite(movie.id) == true,
                        recommendationReason = movie.sourceCredit.takeIf {
                            multiSource && displayed != null && !movie.id.startsWith("tvbox:${state.sourceId}:") && it.isNotBlank()
                        }?.removePrefix("片源：") ?: displayed?.getOrNull(index)?.reason,
                        onLongClick = onQuickActionMovie?.let { action -> { action(movie) } },
                    ) {
                        inspect(movie, historyByMovieId[movie.id])
                    }
                }
            }
            if (showPaginationSkeletons) {
                items(
                    count = paginationSkeletonCount(state.movies.size, columns),
                    key = { "page-skeleton-$it" },
                    contentType = { "skeleton" },
                ) {
                    PosterSkeletonCard()
                }
            }
        }
        item(key = "home-footer", contentType = "footer", span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth().padding(vertical = Theme.Space.Section), contentAlignment = Alignment.Center) {
                if (state.loadError != null) Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium)) {
                    WallpaperText(state.loadError.orEmpty(), style = Theme.Type.Caption, color = Theme.Colors.Muted)
                    ActionButton("点击重试", state::retryLoad, primary = false)
                } else if (sparse && state.hasMore && !state.loading && displayedMovies.isNotEmpty()) {
                    ActionButton("再找一页", state::nextPage, primary = false)
                } else if (!showPaginationSkeletons && (state.loading || (state.movies.isEmpty() && state.hasMore))) {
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
            if (mayPrefetch && state.hasMore && !state.loading && state.loadError == null) {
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
            val pillWidth = if (wideContent) Modifier.widthIn(max = 720.dp).fillMaxWidth() else Modifier.fillMaxWidth()
            AmbientGlassSurface(
                pillWidth,
                shape = pillShape,
                lightResponse = false,
                style = CatalogGlassStyle.SCROLL,
            ) {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .background(Theme.Colors.Surface.copy(alpha = if (Theme.isDark) 0.06f else 0.08f))
                        .padding(horizontal = Theme.Space.Small),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                ) {
                    Row(
                        Modifier.heightIn(min = Theme.Size.Touch)
                            .widthIn(max = 116.dp)
                            .dampedJellyClickable(tier = JellyPressTier.COMPACT_FULL, cancelOnDrag = true, shape = pillShape) {
                                panels.open(HomePanel.SOURCES)
                            }
                            .padding(horizontal = Theme.Space.Small),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                    ) {
                        BrandIcon(Modifier.size(22.dp))
                        AppText(currentSourceName, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 1)
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        AppText(
                            if (state.query.isNotBlank()) state.query else "墨映",
                            style = Theme.Type.Title,
                            maxLines = 1,
                        )
                    }
                    IconAction("搜索影片", Theme.IconPaths.Search, { panels.open(HomePanel.SEARCH) }, jellyTier = JellyPressTier.COMPACT_FULL, cancelOnDrag = true)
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
                style = CatalogGlassStyle.SCROLL,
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
    }
    }
}

/** 首页第一眼 2.1:1 电影银幕画幅续播 Hero 卡：backdrop 优先、柔和影院底罩、2.5dp 进度轨与右下液态玻璃播放圆钮。 */
@Composable
private fun CinemaResumeHeroCard(
    movie: Movie,
    record: WatchHistory,
    loadingDeferred: Boolean,
    heroState: HeroTransitionState?,
    hasMoreRecent: Boolean,
    showingMoreRecent: Boolean,
    onToggleMoreRecent: () -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    fixedHeight: Dp? = null,
) {
    val heroShape = RoundedCornerShape(24.dp)
    val rimBrush = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = if (Theme.isDark) 0.26f else 0.45f),
            Color.White.copy(alpha = 0.06f),
            Color.Black.copy(alpha = 0.22f),
        ),
    )
    val scrimBrush = Brush.verticalGradient(
        0f to Color(0x42070B12),
        0.34f to Color(0x18070B12),
        0.64f to Color(0x9A070B12),
        1f to Color(0xEB070B12),
    )
    val artwork = movie.backdrop.ifBlank { movie.poster }
    val watched = isHistoryWatched(record)
    val remainingMillis = (record.durationMillis - record.positionMillis).coerceAtLeast(0L)
    val subtitle = when {
        watched -> "${episodeLabel(movie, record.episode)} · 已看完"
        record.durationMillis > record.positionMillis && remainingMillis > 0L ->
            "${episodeLabel(movie, record.episode)} · 已看 ${formatTime(record.positionMillis)} · 剩 ${formatTime(remainingMillis)}"
        else -> "${episodeLabel(movie, record.episode)} · 已看 ${formatTime(record.positionMillis)}"
    }
    val progressFraction = if (record.durationMillis > Playback.Start) {
        (record.positionMillis.toFloat() / record.durationMillis).coerceIn(0f, 1f)
    } else 0f

    val sizeModifier = if (fixedHeight != null) {
        modifier.height(fixedHeight)
    } else {
        modifier.fillMaxWidth().aspectRatio(2.1f)
    }
    Box(
        sizeModifier
            .appleFloatingShadow(heroShape, elevation = 20.dp)
            .clip(heroShape)
            .heroPosterAnchor(heroState, movie.id)
            .background(Theme.Colors.Surface)
            .hapticClickable(onClick = onOpen)
            .border(Theme.Space.Hairline, rimBrush, heroShape),
    ) {
        if (artwork.isNotBlank()) {
            AssetImage(
                artwork,
                movie.title,
                Modifier.matchParentSize(),
                contentScale = ContentScale.Crop,
                loadingDeferred = loadingDeferred,
            )
        }
        Box(Modifier.matchParentSize().background(scrimBrush))

        // 顶部状态与展开条
        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().padding(Theme.Space.Medium),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                    .background(Color(0x660A101B))
                    .border(Theme.Space.Hairline, Color.White.copy(alpha = 0.22f), RoundedCornerShape(Theme.Radius.Pill))
                    .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Tiny),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
            ) {
                AppIcon(Theme.IconPaths.Play, Modifier.size(11.dp), tint = Theme.Colors.Accent, filled = true)
                AppText("继续观看", style = Theme.Type.Micro, color = Theme.Colors.OnMedia)
            }
            if (hasMoreRecent) {
                Box(
                    Modifier.heightIn(min = 32.dp)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(Color(0x660A101B))
                        .border(Theme.Space.Hairline, Color.White.copy(alpha = 0.20f), RoundedCornerShape(Theme.Radius.Pill))
                        .hapticClickable(onClick = onToggleMoreRecent)
                        .padding(horizontal = Theme.Space.Medium),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText(
                        if (showingMoreRecent) "收起最近" else "最近观看",
                        style = Theme.Type.Micro,
                        color = Theme.Colors.OnMedia,
                    )
                }
            }
        }

        // 底部标题、进度与右下角玻璃播放圆钮
        Row(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(Theme.Space.Large),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        ) {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
            ) {
                AppText(movie.title, style = Theme.Type.Title, color = Theme.Colors.OnMedia, maxLines = 2)
                AppText(
                    subtitle,
                    style = Theme.Type.NumericCaption,
                    color = Theme.Colors.MediaSecondary,
                    maxLines = 1,
                )
                val heroSkin = Theme.effectiveSliderSkin
                val heroAccent = Theme.Colors.Accent
                val reduced = LocalReducedMotion.current || !LocalPageActive.current || !LocalWindowInfo.current.isWindowFocused
                var heroFlow by remember(heroSkin, reduced) { mutableFloatStateOf(0f) }
                LaunchedEffect(heroSkin, reduced, progressFraction) {
                    if (reduced || progressFraction <= 0.01f) {
                        heroFlow = 0f
                        return@LaunchedEffect
                    }
                    var start = 0L
                    var last = 0L
                    while (true) {
                        val now = withFrameNanos { it }
                        if (start == 0L) start = now
                        if (now - last >= 40_000_000L) {
                            last = now
                            heroFlow = ((now - start) / 1_000_000_000f * 0.36f) % 1f
                        }
                    }
                }
                Canvas(
                    Modifier.fillMaxWidth().padding(top = Theme.Space.Tiny).height(4.dp),
                ) {
                    val y = size.height * 0.5f
                    val h = size.height
                    val cap = h * 0.5f
                    val end = (size.width - cap).coerceAtLeast(cap)
                    drawLine(Color.White.copy(alpha = 0.24f), Offset(cap, y), Offset(end, y), h, StrokeCap.Round)
                    if (progressFraction > 0.005f) {
                        val playedEnd = cap + (end - cap) * progressFraction
                        drawSkinnedPlayedTrack(heroSkin, cap, playedEnd, y, h, heroAccent, 0.25f, heroFlow)
                    }
                }
            }
            val playShape = RoundedCornerShape(Theme.Radius.Pill)
            Box(
                Modifier.size(46.dp)
                    .clip(playShape)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = 0.28f),
                                Color.White.copy(alpha = 0.14f),
                            ),
                        ),
                    )
                    .border(Theme.Space.Hairline, Color.White.copy(alpha = 0.42f), playShape),
                contentAlignment = Alignment.Center,
            ) {
                AppIcon(Theme.IconPaths.Play, Modifier.size(20.dp).offset(x = 1.dp), tint = Theme.Colors.OnMedia, filled = true)
            }
        }
    }
}
