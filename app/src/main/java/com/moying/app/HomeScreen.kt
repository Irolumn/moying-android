package com.moying.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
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
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.absoluteValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class CollapsedHeaderMetrics(
    val showLeadingBrand: Boolean,
    val showTrailingActions: Boolean,
    val sourceMaxWidthDp: Int,
    val centerSafeHorizontalPaddingDp: Int,
)

/**
 * 折叠态悬浮胶囊顶栏自适应几何参数：
 * - 平板侧轨已常驻品牌与搜索/设置，自动隐藏重复入口；
 * - 手机端按可用净宽动态限制片源宽度并为中间标题预留对称安全距，杜绝窄屏与长搜索词撞车。
 */
internal fun resolveCollapsedHeaderMetrics(
    barInnerWidthDp: Int,
    useTabletSideRail: Boolean,
): CollapsedHeaderMetrics {
    val safeWidth = barInnerWidthDp.coerceAtLeast(280)
    if (useTabletSideRail) {
        val sourceMax = (safeWidth * 0.28f).toInt().coerceIn(112, 160)
        return CollapsedHeaderMetrics(
            showLeadingBrand = false,
            showTrailingActions = false,
            sourceMaxWidthDp = sourceMax,
            centerSafeHorizontalPaddingDp = (sourceMax + 8).coerceAtMost((safeWidth / 2 - 48).coerceAtLeast(96)),
        )
    }
    val trailingReservedDp = 94
    val sourceMax = (safeWidth * 0.30f).toInt().coerceIn(88, 128)
    val symmetricSafe = maxOf(sourceMax, trailingReservedDp) + 6
    val maxAllowedPad = (safeWidth / 2 - 44).coerceAtLeast(trailingReservedDp)
    val clampedPad = symmetricSafe.coerceAtMost(maxAllowedPad)
    return CollapsedHeaderMetrics(
        showLeadingBrand = true,
        showTrailingActions = true,
        sourceMaxWidthDp = minOf(sourceMax, clampedPad - 4).coerceAtLeast(80),
        centerSafeHorizontalPaddingDp = clampedPad,
    )
}

/** 首页只呈现 Main 持有的状态；支持顶部片源名直切、下拉刷新、始终可用的跨源搜和海报长按快捷菜单。 */
@OptIn(ExperimentalLayoutApi::class)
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
    onShowUpdates: () -> Unit = {},
    onMeal: () -> Unit = {},
    onOpenIssue: () -> Unit = {},
    firstUse: FirstUseActions? = null,
) {
    fun inspect(film: Movie, history: WatchHistory?) {
        if (state.filmQuery.episode != null) return onOpenMovie(film, history)
        if (cinemaHome && onDetails != null) onDetails(film) else onOpenMovie(film, history)
    }
    val tvBox = repository as? TvBoxMovieRepository
    val feedback = LocalInteractionHaptics.current
    val updates = tvBox?.newEpisodes.orEmpty().mapTo(hashSetOf()) { tvBox?.favoriteId(it) ?: it }
    val recent by remember(repository) {
        derivedStateOf {
            val updated = tvBox?.newEpisodes.orEmpty()
            val rows = repository.history.asSequence().mapNotNull { record ->
                val film = repository.getMovie(record.movieId) ?: return@mapNotNull null
                val favorite = tvBox?.favoriteId(film.id)?.takeIf { it in updated }
                val fresh = favorite?.let(repository::getMovie)
                val projected = fresh?.let { repository.historyFor(it.id) }
                val row = if (fresh != null && projected != null) fresh to projected else film to record
                if (isHistoryWatched(row.second) &&
                    nextMainEpisode(row.first, repository.getPlaybackRoutes(row.first.id), row.second) == null
                ) null else row
            }
            rows.distinctBy { it.first.workKey() }.take(5).toList()
        }
    }
    val resumeLabels = remember(recent, updates) {
        recent.associate { (film, rec) ->
            val updated = film.id in updates || tvBox?.favoriteId(film.id)?.let { it in updates } == true
            val next = nextMainEpisode(film, repository.getPlaybackRoutes(film.id), rec)
            val badge = repository.tracking(film, rec, updated)
            film.id to when {
                next != null -> (if (updated) "有新集 · " else "") + "接着看第 ${next.displayEpisode} 集"
                updated && badge != null -> "有新集 · " + badge.label
                else -> null
            }
        }
    }
    fun resumeFilm(film: Movie, rec: WatchHistory) = onOpenMovie(film, repository.seriesResume(film, rec))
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
    // 切换推荐分栏或“换一部”时保留上一份有效结果直到异步重排落定，杜绝影院聚光灯卸载、续播卡跳变与骨架屏闪烁。
    var lastSettledFeed by remember(state.sourceId, state.catalogKey) { mutableStateOf<FeedResult?>(null) }
    SideEffect {
        if (feed != null) lastSettledFeed = feed
    }
    val effectiveFeed = feed ?: lastSettledFeed?.takeIf { it.items.isNotEmpty() }
    val similarAnchor = effectiveFeed?.anchor
    val displayed = if (state.catalogKey.isRecommendation) effectiveFeed?.items.orEmpty() else null
    val displayedMovies = remember(displayed, state.movies.toList(), state.filmQuery) {
        displayed?.map { it.movie } ?: state.movies.toList().sortedByDescending(state.filmQuery::accepts)
    }
    val ranking = state.catalogKey.isRecommendation && state.movies.isNotEmpty() && effectiveFeed?.count != state.movies.size
    val sparse = (effectiveFeed?.sparsePages ?: 0) >= 2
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
    val reducedMotion = LocalReducedMotion.current
    val pullIndicatorOffset by animateFloatAsState(
        if (pullDistance > 4f) pullDistance else 0f,
        AppleMotion.floatSmooth(reducedMotion),
        label = "home-pull-refresh",
    )

    val windowLayout = LocalWindowLayout.current
    val currentSourceName = tvBox?.sources?.find { it.id == state.sourceId }?.name ?: "片源"
    val currentSourceStatusColor = when {
        state.loadError != null -> Theme.Colors.Danger
        state.loading -> Theme.Colors.Warning
        state.movies.isNotEmpty() -> Theme.Colors.Success
        else -> Theme.Colors.Muted
    }
    val canSearchOtherSources = tvBox != null && state.query.isNotBlank() && tvBox.sources.any { it.id != state.sourceId }
    val headerScrollScope = rememberCoroutineScope()
    val collapseThresholdPx = with(density) { 82.dp.toPx() }
    val topScrimRampPx = with(density) { 64.dp.toPx() }
    val headerCollapsed by remember(state.gridState, collapseThresholdPx) {
        derivedStateOf {
            state.gridState.firstVisibleItemIndex > 0 || state.gridState.firstVisibleItemScrollOffset > collapseThresholdPx
        }
    }
    val topEdgeScrimProgress by remember(state.gridState, topScrimRampPx) {
        derivedStateOf {
            resolveTopEdgeScrimProgress(
                firstVisibleIndex = state.gridState.firstVisibleItemIndex,
                firstVisibleOffsetPx = state.gridState.firstVisibleItemScrollOffset,
                rampDistancePx = topScrimRampPx,
            )
        }
    }
    val gridSpringChain = rememberGridSpringChainState(enabled = active)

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
                    if (change.pressed && delta.y > slop) change.consume()
                    val overshoot = (delta.y - slop).coerceAtLeast(0f)
                    val distance = AppleMotion.rubberBand(overshoot, refreshMaxPx * 1.45f, constant = 0.58f)
                        .coerceIn(0f, refreshMaxPx)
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
    val wideContent = windowLayout.isWide
    val sideBySideHero = windowLayout.useSideBySideHomeHero
    val columns = if (maxWidth < 348.dp || (density.fontScale >= 1.4f && maxWidth < 480.dp)) {
        2
    } else windowLayout.posterColumnsFor(maxWidth.value)
    val availableWidth = maxWidth
    val horizontalPadding = if (wideContent) Theme.Space.XXLarge else Theme.Space.Page
    val gridGap = if (wideContent) Theme.Space.Large else Theme.Space.Medium
    val batchTracker = remember(state.catalogKey) { intArrayOf(0, 0) }
    val currentBatchStart = when {
        displayedMovies.size > batchTracker[1] -> batchTracker[1]
        displayedMovies.size < batchTracker[1] -> 0
        else -> batchTracker[0]
    }
    SideEffect {
        batchTracker[0] = currentBatchStart
        batchTracker[1] = displayedMovies.size
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = state.gridState,
        modifier = Modifier.fillMaxSize()
            .nestedScroll(gridSpringChain.connection)
            .graphicsLayer { translationY = pullIndicatorOffset * .35f },
        contentPadding = PaddingValues(start = horizontalPadding, end = horizontalPadding, bottom = bottomPadding + Theme.Space.Medium),
        horizontalArrangement = Arrangement.spacedBy(gridGap),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Page),
    ) {
        item(key = "home-header", contentType = "header", span = { GridItemSpan(maxLineSpan) }) {
            Column {
                Row(
                    Modifier.fillMaxWidth().padding(top = Theme.Space.Medium),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(Modifier.weight(1f).searchNeighbors(panels), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        val pack = Theme.stylePack
                        val smallTitle = availableWidth < 360.dp || density.fontScale > 1.3f
                        if (!windowLayout.useTabletSideRail && !pack.isEditionCover) {
                            BrandIcon(Modifier.size(Theme.Size.Badge))
                        }
                        if (pack.isEditionCover) {
                            val brand = Modifier.weight(1f)
                            Column(if (pack == AppStylePack.JOURNAL) brand.hapticClickable(onClick = onOpenIssue) else brand) {
                                WallpaperText(
                                    if (pack == AppStylePack.JOURNAL) "墨映周刊" else "墨映",
                                    style = if (smallTitle || pack == AppStylePack.JOURNAL) Theme.Type.Title else Theme.Type.Brand,
                                    color = Theme.Colors.Text, maxLines = 1,
                                )
                                val caption = when {
                                    pack != AppStylePack.JOURNAL -> pack.label
                                    !cinemaHome || !state.catalogKey.isRecommendation -> issueNumber(rememberIssueMonday()) + "  ›"
                                    else -> "本周片单  ›"
                                }
                                if (caption.isNotBlank()) WallpaperText(caption, style = Theme.Type.NumericMicro,
                                    color = Theme.Colors.Accent, maxLines = 1)
                            }
                        } else {
                            WallpaperText("墨映", style = if (smallTitle) Theme.Type.Title else Theme.Type.Brand,
                                color = Theme.Colors.Text, maxLines = 1)
                        }
                    }
                    CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
                        val actionWidth = (availableWidth - horizontalPadding * 2 - 112.dp).coerceAtLeast(132.dp)
                        Box(Modifier.widthIn(max = actionWidth).searchNeighbors(panels, actions = true)) {
                            HomeGlassActions(panels, currentSourceName, currentSourceStatusColor)
                        }
                    }
                }
                if (firstUse != null && state.catalogKey.isRecommendation) {
                    FirstUseCard(firstUse, enabled = !state.importBusy && !state.sourceCheckRunning)
                }
                if (state.importBusy || state.importMessage != null) {
                    WallpaperText(if (state.importBusy) "正在导入片源…" else state.importMessage.orEmpty(), style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.padding(top = Theme.Space.Small))
                }
                if (state.refreshRequested && !state.loading && !state.loadError.isNullOrBlank() && state.movies.isNotEmpty()) {
                    WallpaperText(
                        state.loadError.orEmpty(),
                        style = Theme.Type.Caption,
                        color = Theme.Colors.Secondary,
                        modifier = Modifier.padding(top = Theme.Space.Small),
                    )
                }
                if (state.query.isNotBlank()) {
                    val queryHint = if (state.loading) "正在搜索 · ${state.filmQuery.raw}" else "搜索 · ${state.filmQuery.raw}"
                    Row(Modifier.fillMaxWidth().padding(top = Theme.Space.Medium), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier.weight(Theme.Size.Weight).heightIn(min = Theme.Size.Touch)
                                .hapticClickable { panels.open(HomePanel.SEARCH) },
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            WallpaperText(queryHint, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = Theme.Size.SingleLine)
                        }
                        Box(Modifier.heightIn(min = Theme.Size.Touch).petObstacle().hapticClickable { state.setQuery("") }.padding(horizontal = Theme.Space.Medium), contentAlignment = Alignment.Center) {
                            AppText("清空", style = Theme.Type.Label, color = Theme.Colors.Accent)
                        }
                    }
                }
                CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
                    CatalogBrowseHeader(
                        state,
                        Modifier.padding(top = Theme.Space.Large)
                            .momoLedge(
                                id = "home-categories",
                                kind = MomoLedgeKind.BAR,
                                cornerRadius = 16.dp,
                                allowPeekBehind = false,
                                label = "分类栏",
                            )
                            .petObstacle(),
                    )
                }
                val showRecommendations = state.catalogKey.isRecommendation
                val spotlight = if (cinemaHome && showRecommendations) {
                    val favorites = tvBox?.favorites.orEmpty()
                    val monday = if (Theme.stylePack == AppStylePack.JOURNAL) rememberIssueMonday() else null
                    remember(displayedMovies, recent, favorites, feedbackSnapshot, monday) {
                        val eligible = selectSpotlightFilms(displayedMovies, recent.map { it.first } + favorites, feedbackSnapshot)
                        val featured = if (monday != null) weeklyCovers(eligible, monday) else eligible
                        val first = recent.firstOrNull()?.first?.workKey()
                        featured.filterNot { it.workKey() == first }
                    }
                } else emptyList()
                val showRecentRow = recent.isNotEmpty() && showRecommendations && panels.active != HomePanel.SEARCH
                if (showRecommendations && panels.active != HomePanel.SEARCH) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = Theme.Space.Medium).petObstacle(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        WallpaperText(if (showRecentRow) "接着看" else "今天看什么", modifier = Modifier.weight(1f),
                            style = Theme.Type.Label, maxLines = 1)
                        if (tvBox?.favorites?.isNotEmpty() == true) {
                            PlayerChip(if (updates.isEmpty()) "追更" else "追更 · ${updates.size} 部",
                                onShowUpdates, selected = updates.isNotEmpty(), glass = true)
                        }
                        PlayerChip("下饭模式", onMeal, glass = true)
                    }
                }
                if (sideBySideHero && spotlight.isNotEmpty() && showRecentRow) {
                    // 宽屏影院首页：将聚光灯与续播卡同排 1.6 : 1 并列，多剧续播支持右侧直接横滑切换。
                    val (resumeMovie, resume) = recent.first()
                    val atTop by remember(state.gridState) {
                        derivedStateOf { state.gridState.firstVisibleItemIndex == 0 && state.gridState.firstVisibleItemScrollOffset < 250 }
                    }
                    Spacer(Modifier.height(Theme.Space.Page))
                    Row(
                        Modifier.fillMaxWidth().height(244.dp),
                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Large),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Box(Modifier.weight(1.6f).fillMaxHeight()) {
                            CinemaSpotlight(
                                films = spotlight,
                                library = tvBox, onPlay = onOpenMovie, onOpenIssue = onOpenIssue,
                                idle = atTop && !deferNewPosters,
                                wide = wideContent,
                                heroState = heroState,
                                onLongClick = onQuickActionMovie,
                            ) { film ->
                                inspect(film, repository.historyFor(film.id))
                            }
                        }
                        if (recent.size > 1) {
                            val sideResumePager = rememberPagerState(pageCount = { recent.size })
                            HorizontalPager(
                                state = sideResumePager,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                pageSpacing = Theme.Space.Small,
                                key = { recent[it].first.id },
                            ) { idx ->
                                val (itemMovie, itemRecord) = recent[idx]
                                CinemaResumeHeroCard(
                                    movie = itemMovie,
                                    record = itemRecord,
                                    loadingDeferred = deferNewPosters,
                                    heroState = if (idx == sideResumePager.currentPage) heroState else null,
                                    pagerBadge = "${idx + 1}/${recent.size}",
                                    pageOffsetProvider = { (sideResumePager.currentPage - idx) + sideResumePager.currentPageOffsetFraction },
                                    onLongClick = onQuickActionMovie?.let { handler -> { handler(itemMovie) } },
                                    resumeLabel = resumeLabels[itemMovie.id],
                                    onOpen = { resumeFilm(itemMovie, itemRecord) },
                                    modifier = Modifier.fillMaxSize(),
                                    fixedHeight = 244.dp,
                                )
                            }
                        } else {
                            CinemaResumeHeroCard(
                                movie = resumeMovie,
                                record = resume,
                                loadingDeferred = deferNewPosters,
                                heroState = heroState,
                                onLongClick = onQuickActionMovie?.let { handler -> { handler(resumeMovie) } },
                                resumeLabel = resumeLabels[resumeMovie.id],
                                onOpen = { resumeFilm(resumeMovie, resume) },
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                fixedHeight = 244.dp,
                            )
                        }
                    }
                } else {
                if (showRecentRow) {
                    val (resumeMovie, resume) = recent.first()
                    Spacer(Modifier.height(Theme.Space.Medium))
                    if (spotlight.isNotEmpty() && !sideBySideHero) {
                        CompactResumeStrip(
                            recent = recent,
                            heroState = heroState,
                            onLongClick = onQuickActionMovie,
                            resumeLabels = resumeLabels,
                            onOpen = ::resumeFilm,
                        )
                    } else if (sideBySideHero) {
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
                                    onLongClick = onQuickActionMovie?.let { handler -> { handler(resumeMovie) } },
                                    resumeLabel = resumeLabels[resumeMovie.id],
                                    onOpen = { resumeFilm(resumeMovie, resume) },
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
                                                    .hapticClickable {
                                                        heroState?.selectNextSlot("recent-list")
                                                        resumeFilm(movie, record)
                                                    }
                                                    .padding(horizontal = Theme.Space.Small, vertical = Theme.Space.XSmall),
                                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                if (movie.poster.isNotBlank()) {
                                                    AssetImage(
                                                        movie.poster,
                                                        movie.title,
                                                        Modifier.width(36.dp).aspectRatio(Theme.Size.CoverAspect)
                                                            .heroPosterAnchor(heroState, movie.id, slot = "recent-list", artwork = movie.poster, cornerRadius = Theme.Radius.Poster)
                                                            .clip(RoundedCornerShape(Theme.Radius.Poster)),
                                                        loadingDeferred = deferNewPosters,
                                                    )
                                                }
                                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                                    WallpaperText(movie.title, style = Theme.Type.Label, color = Theme.Colors.Text, maxLines = 1)
                                                    WallpaperText(
                                                        "${episodeLabel(movie, record.displayEpisode)} · 已看 ${formatTime(record.positionMillis)}",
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
                                onLongClick = onQuickActionMovie?.let { handler -> { handler(resumeMovie) } },
                                resumeLabel = resumeLabels[resumeMovie.id],
                                onOpen = { resumeFilm(resumeMovie, resume) },
                                modifier = Modifier.widthIn(max = 760.dp).fillMaxWidth(),
                                fixedHeight = heroHeight,
                            )
                        }
                    } else {
                        // 手机与窄折叠屏：折叠屏限高 224dp 防止撑出巨型卡片，多剧使用 HorizontalPager Peek（右侧自然露出约 10% 下一部）。
                        val boundedHeroHeight = if (wideContent) 224.dp else null
                        if (recent.size > 1) {
                            val resumePager = rememberPagerState(pageCount = { recent.size })
                            HorizontalPager(
                                state = resumePager,
                                modifier = Modifier.fillMaxWidth(),
                                contentPadding = PaddingValues(end = 34.dp),
                                pageSpacing = Theme.Space.Medium,
                                key = { recent[it].first.id },
                            ) { idx ->
                                val (itemMovie, itemRecord) = recent[idx]
                                val pageOffset = { (resumePager.currentPage - idx) + resumePager.currentPageOffsetFraction }
                                CinemaResumeHeroCard(
                                    movie = itemMovie,
                                    record = itemRecord,
                                    loadingDeferred = deferNewPosters,
                                    heroState = if (idx == resumePager.currentPage) heroState else null,
                                    pagerBadge = "${idx + 1}/${recent.size}",
                                    pageOffsetProvider = pageOffset,
                                    onLongClick = onQuickActionMovie?.let { handler -> { handler(itemMovie) } },
                                    resumeLabel = resumeLabels[itemMovie.id],
                                    onOpen = { resumeFilm(itemMovie, itemRecord) },
                                    modifier = Modifier.graphicsLayer {
                                        val distance = pageOffset().absoluteValue.coerceIn(0f, 1f)
                                        val s = 1f - distance * 0.045f
                                        scaleX = s
                                        scaleY = s
                                        alpha = 1f - distance * 0.22f
                                    },
                                    fixedHeight = boundedHeroHeight,
                                )
                            }
                        } else {
                            CinemaResumeHeroCard(
                                movie = resumeMovie,
                                record = resume,
                                loadingDeferred = deferNewPosters,
                                heroState = heroState,
                                onLongClick = onQuickActionMovie?.let { handler -> { handler(resumeMovie) } },
                                resumeLabel = resumeLabels[resumeMovie.id],
                                onOpen = { resumeFilm(resumeMovie, resume) },
                                fixedHeight = boundedHeroHeight,
                            )
                        }
                    }
                }
                if (spotlight.isNotEmpty()) {
                    Spacer(Modifier.height(Theme.Space.Large))
                    val atTop by remember(state.gridState) {
                        derivedStateOf { state.gridState.firstVisibleItemIndex == 0 && state.gridState.firstVisibleItemScrollOffset < 250 }
                    }
                    CinemaSpotlight(
                        films = spotlight,
                        library = tvBox, onPlay = onOpenMovie, onOpenIssue = onOpenIssue,
                        idle = atTop && !deferNewPosters,
                        wide = wideContent,
                        heroState = heroState,
                        onLongClick = onQuickActionMovie,
                    ) { film ->
                        inspect(film, repository.historyFor(film.id))
                    }
                }
                }
                if (!showRecommendations) {
                    Spacer(Modifier.height(Theme.Space.Large))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        SectionTitle(
                            when {
                                state.query.isNotBlank() -> "搜索结果"
                                state.category == CatalogRecommend -> "筛选结果"
                                else -> state.catalog.channels.firstOrNull { it.id == state.category }?.label ?: "片库"
                            },
                            if (state.query.isNotBlank() && state.crossSourceTotal == 0 && !state.loading && state.loadError == null) "${state.movies.size} 部" else null,
                            Modifier.weight(Theme.Size.Weight),
                        )
                        if (canSearchOtherSources) {
                            CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
                                AmbientGlassSurface(
                                    shape = RoundedCornerShape(Theme.Radius.Dock),
                                    style = CatalogGlassStyle.SCROLL,
                                    pressDeformation = true,
                                    pressTier = JellyPressTier.LIGHT,
                                ) {
                                    Box(
                                        Modifier.heightIn(min = Theme.Size.Touch)
                                            .petObstacle().hapticClickable {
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
                    }
                }
                if (showRecommendations && state.movies.isNotEmpty()) {
                    val momoAppCtx = androidx.compose.ui.platform.LocalContext.current.applicationContext
                    val momoPersona = AiPersonaStore.rememberCurrent()
                    val momoMemory = AiMemoryStore.rememberSnapshot()
                    val memories = momoMemory.recalled
                    val allowAuto = momoMemory.autoEnabled && AiDailyPicksStore.rememberAutomatic()
                    val memoryRevision = AiMemoryStore.generation
                    val hasPersonalTaste = repository.history.any { !it.movieId.isDeviceMovieId() } ||
                        tvBox?.favorites?.isNotEmpty() == true ||
                        memories.isNotEmpty()
                    if (hasPersonalTaste) {
                        var dailyOffset by remember(state.sourceId) { mutableIntStateOf(0) }
                        val todayKey = java.time.LocalDate.now().toString()
                        val favList = tvBox?.favorites.orEmpty().toList()
                        val history = repository.history.toList()
                        val watchedIds = remember(history) {
                            history.mapTo(hashSetOf()) { it.movieId }
                        }
                        val watchedTitleKeys = remember(history) {
                            history.mapNotNull { repository.getMovie(it.movieId)?.recommendationTitleKey() }.toSet()
                        }
                        val candidateMovies = remember(
                            state.movies.toList(),
                            state.sourceId,
                            watchedIds,
                            watchedTitleKeys,
                            favList,
                            feedbackSnapshot,
                            memories,
                            todayKey,
                            dailyOffset,
                        ) {
                            AiDailyPicksLogic.selectThreeCandidates(
                                catalog = state.movies.toList(),
                                watchedIds = watchedIds,
                                watchedTitleKeys = watchedTitleKeys,
                                favoriteMovies = favList,
                                feedback = feedbackSnapshot,
                                memories = memories,
                                refreshOffset = dailyOffset,
                            )
                        }
                        var dailyPicks by remember(candidateMovies, todayKey, state.sourceId, dailyOffset, allowAuto, memoryRevision, favList) {
                            val cached = if (allowAuto) AiDailyPicksStore.loadCached(momoAppCtx, todayKey, state.sourceId, dailyOffset) else null
                            val cachedValid = cached?.takeIf { list ->
                                list.all { p -> candidateMovies.any { it.id == p.movieId } }
                            }
                            mutableStateOf(
                                cachedValid ?: candidateMovies.map { m ->
                                    val meta = listOf(
                                        m.year.trim().take(4),
                                        m.genres.ifBlank { m.category }.trim().take(12),
                                        m.score.trim().takeIf { it.isNotBlank() && it != "0" && it != "0.0" }?.let { "${it}分" }.orEmpty(),
                                    ).filter { it.isNotBlank() }.joinToString(" · ")
                                    AiDailyPick(
                                        movieId = m.id,
                                        title = m.title,
                                        meta = meta,
                                        reason = AiDailyPicksLogic.fallbackReason(m, favList, memories),
                                        aiEnhanced = false,
                                    )
                                },
                            )
                        }
                        LaunchedEffect(active, allowAuto, memoryRevision, candidateMovies, todayKey, state.sourceId, dailyOffset, momoPersona.displayName) {
                            if (!active || !allowAuto || candidateMovies.isEmpty() || dailyPicks.all { it.aiEnhanced }) return@LaunchedEffect
                            val recentNames = recentAiFilms(repository.history) { repository.getMovie(it) }
                            val enhanced = AiDailyPicksStore.enhanceWithMomo(
                                context = momoAppCtx,
                                candidates = candidateMovies,
                                recentWatched = recentNames,
                                memories = memories,
                                persona = momoPersona,
                            )
                            if (enhanced.isNotEmpty() && memoryRevision == AiMemoryStore.generation &&
                                AiDailyPicksStore.automatic(momoAppCtx)) {
                                val updated = dailyPicks.map { pick ->
                                    enhanced[pick.movieId]?.let { pick.copy(reason = it, aiEnhanced = true) } ?: pick
                                }
                                dailyPicks = updated
                                AiDailyPicksStore.saveCached(momoAppCtx, todayKey, state.sourceId, dailyOffset, updated)
                            }
                        }
                        if (dailyPicks.isNotEmpty()) {
                            Spacer(Modifier.height(Theme.Space.Medium))
                            MomoDailyPicksSection(
                                aiName = momoPersona.displayName,
                                picks = dailyPicks,
                                movies = candidateMovies,
                                onOpenMovieId = { id ->
                                    val target = candidateMovies.firstOrNull { it.id == id } ?: repository.getMovie(id)
                                    if (target != null) inspect(target, repository.historyFor(target.id))
                                },
                                onRefresh = { dailyOffset++ },
                                onDismissPick = recommendationFeedback?.let { fb ->
                                    { id ->
                                        val target = candidateMovies.firstOrNull { it.id == id } ?: repository.getMovie(id)
                                        if (target != null) {
                                            fb.markNotInterested(target)
                                            dailyOffset++
                                        }
                                    }
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(Theme.Space.Small))
                    val modeItems = remember {
                        RecommendationMode.entries.map { SlidingPillItem(it.name, it.label) }
                    }
                    CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
                        Box(
                            Modifier.fillMaxWidth()
                                .padding(top = Theme.Space.Small)
                                .momoLedge(
                                    id = "home-mode-bar",
                                    kind = MomoLedgeKind.BAR,
                                    cornerRadius = Theme.Radius.Dock,
                                    allowPeekBehind = false,
                                    label = "推荐分栏",
                                )
                                .petObstacle(),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            AmbientGlassSurface(
                                shape = RoundedCornerShape(Theme.Radius.Dock),
                                lightResponse = false,
                                style = CatalogGlassStyle.SCROLL,
                            ) {
                                SlidingGlassPillRow(
                                    items = modeItems,
                                    selectedId = recommendationMode.name,
                                    onSelect = { selectedName ->
                                        RecommendationMode.entries.firstOrNull { it.name == selectedName }?.let {
                                            recommendationMode = it
                                        }
                                    },
                                    textStyle = Theme.Type.Label,
                                    compactWrap = true,
                                    itemRole = Role.Tab,
                                    minItemHeight = Theme.Size.Touch,
                                    minItemWidth = ((availableWidth - horizontalPadding * 2 - 20.dp) / 4).coerceIn(60.dp, 116.dp),
                                    itemHorizontalPadding = Theme.Space.Small,
                                    itemSpacing = Theme.Space.XSmall,
                                    containerHorizontalPadding = Theme.Space.XSmall,
                                    containerVerticalPadding = 3.dp,
                                    pillVerticalInset = 1.dp,
                                )
                            }
                        }
                    }
                    val compactControls = availableWidth < 380.dp || density.fontScale > 1.15f
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = Theme.Size.Touch),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                    ) {
                        val modeHint = when (recommendationMode) {
                            RecommendationMode.SIMILAR -> when {
                                similarAnchor == null -> recommendationMode.subtitle
                                effectiveFeed?.anchors.isNullOrEmpty() -> "与《${similarAnchor.title}》风格相近"
                                effectiveFeed?.favoriteAnchor == true -> "因为收藏了《${similarAnchor.title}》"
                                else -> "因为看过《${similarAnchor.title}》"
                            }
                            RecommendationMode.FOR_YOU -> "按你的偏好推荐"
                            RecommendationMode.TRENDING -> "按热度与口碑排序"
                            RecommendationMode.HIDDEN_GEMS -> "高分小众作品"
                        }
                        AnimatedContent(
                            targetState = modeHint,
                            modifier = Modifier.weight(1f),
                            transitionSpec = {
                                fadeIn(tween(if (reducedMotion) 0 else 180)) togetherWith
                                    fadeOut(tween(if (reducedMotion) 0 else 120))
                            },
                            label = "recommend-mode-hint",
                        ) { hint ->
                            WallpaperText(
                                hint,
                                style = Theme.Type.Caption,
                                color = Theme.Colors.Secondary,
                                maxLines = 1,
                            )
                        }
                        if (showMultiSource && recommendationFeedback != null) {
                            CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
                                PlayerChip(
                                    text = if (multiSource) "多源 · 开" else "多源 · 关",
                                    modifier = Modifier.petObstacle().semantics {
                                        role = Role.Switch
                                        contentDescription = if (multiSource) "多源推荐已开启" else "多源推荐已关闭"
                                    },
                                    selected = multiSource,
                                    onClick = recommendationFeedback::toggleMultiSource,
                                    glass = true,
                                )
                            }
                        }
                        if (recommendationMode == RecommendationMode.SIMILAR && (effectiveFeed?.anchors?.size ?: 0) > 1) {
                            Box(
                                Modifier.heightIn(min = Theme.Size.Touch)
                                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                                    .petObstacle().hapticClickable { similarAnchorIndex++ }
                                    .padding(horizontal = Theme.Space.Medium),
                                contentAlignment = Alignment.Center,
                            ) {
                                AppText(
                                    "换一部",
                                    style = Theme.Type.Label,
                                    color = Theme.Colors.Accent,
                                )
                            }
                        }
                        if (state.canReplaceRecommendations) {
                            Row(
                                Modifier.heightIn(min = Theme.Size.Touch).widthIn(min = Theme.Size.Touch)
                                    .petObstacle().hapticClickable(enabled = !state.loading, onClick = state::replaceRecommendations)
                                    .semantics {
                                        role = Role.Button
                                        contentDescription = "换一批推荐影片"
                                    }
                                    .padding(horizontal = Theme.Space.Small),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall, Alignment.CenterHorizontally),
                            ) {
                                val tint = if (state.loading) Theme.Colors.Muted else Theme.Colors.Accent
                                AppIcon(Theme.IconPaths.Refresh, Modifier.size(16.dp), tint = tint)
                                if (!compactControls && recommendationMode != RecommendationMode.SIMILAR) {
                                    AppText("换一批", style = Theme.Type.Label, color = tint, maxLines = 1)
                                }
                            }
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
                    CrossSourceResult(
                        group = group,
                        sourceChecks = state.sourceChecks,
                        onLongClick = onQuickActionMovie,
                    ) { movie -> inspect(movie, repository.historyFor(movie.id)) }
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
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small, Alignment.CenterHorizontally),
                                verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                            ) {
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
                val localBatchIndex = (index - currentBatchStart).coerceAtLeast(0)
                val record = repository.historyFor(movie.id)
                val watchProgress = record?.let { resolveHistoryDisplayState(it, movie.episodeCount).visualProgress }
                CompositionLocalProvider(LocalGlassTuning provides posterGlass) {
                    PlaygroundMovieCard(
                        movie = movie,
                        loadingDeferred = deferNewPosters,
                        animateEntrance = enterOnce,
                        staggerIndex = localBatchIndex,
                        columns = columns,
                        heroState = heroState,
                        isFavorite = tvBox?.isFavorite(movie.id) == true,
                        watchProgress = watchProgress,
                        recommendationReason = movie.sourceCredit.takeIf {
                            multiSource && displayed != null && !movie.id.startsWith("tvbox:${state.sourceId}:") && it.isNotBlank()
                        }?.removePrefix("片源：") ?: displayed?.getOrNull(index)?.reason,
                        onLongClick = onQuickActionMovie?.let { action -> { action(movie) } },
                        springWaveOffsetPx = {
                            computeGridSpringWaveOffsetPx(
                                impulsePx = gridSpringChain.impulsePx,
                                itemIndex = index,
                                firstVisibleIndex = (state.gridState.firstVisibleItemIndex - 1).coerceAtLeast(0),
                                columns = columns,
                                density = density.density,
                            )
                        },
                        modifier = Modifier.animateItem(
                            fadeInSpec = if (reducedMotion) null else tween(220),
                            placementSpec = null,
                            fadeOutSpec = if (reducedMotion) null else tween(160),
                        ),
                    ) {
                        inspect(movie, record)
                    }
                }
            }
            if (showPaginationSkeletons) {
                items(
                    count = paginationSkeletonCount(displayedMovies.size, columns),
                    key = { "page-skeleton-$it" },
                    contentType = { "skeleton" },
                ) {
                    PosterSkeletonCard()
                }
            }
        }
        item(key = "home-footer", contentType = "footer", span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                when {
                    state.crossSourceTotal > 0 -> Unit // 聚合进度与失败重试由 CrossSourceSearchStatus 独立呈现。
                    state.movies.isEmpty() && !state.loading && (!state.hasMore || state.loadError != null) -> {
                        CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
                            CatalogEmptyState(
                                state = state,
                                localOnly = state.catalogKey.isRecommendation && state.sourceId == "local" && sources.size == 1,
                                onOpenSources = { panels.open(HomePanel.SOURCES) },
                                onSearchOtherSources = if (canSearchOtherSources) {
                                    { state.searchOtherSources(tvBox) }
                                } else null,
                            )
                        }
                    }
                    state.loadError != null -> Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                    ) {
                        WallpaperText(state.loadError.orEmpty(), style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                        ActionButton("重试", state::retryLoad, Modifier.widthIn(max = 160.dp), primary = false)
                    }
                    sparse && state.hasMore && !state.loading && displayedMovies.isNotEmpty() ->
                        ActionButton("再找一页", state::nextPage, Modifier.widthIn(max = 180.dp), primary = false)
                    !showPaginationSkeletons && (state.loading || (state.movies.isEmpty() && state.hasMore)) ->
                        WallpaperText("加载中…", style = Theme.Type.Caption, color = Theme.Colors.Muted)
                    else -> Unit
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

    // ColorOS 17 顶部渐进边缘雾面：列表上滑时平滑淡入，让海报自然隐入顶部悬浮栏下方而非硬切。
    TopProgressiveEdgeScrim(
        intensity = topEdgeScrimProgress,
        modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
        scrimHeight = 72.dp,
    )

    // ColorOS 17 风格滚动折叠大标题顶栏：大标题滑出视口后浮现悬浮玻璃紧凑顶栏，统一零过冲收放。
    AnimatedVisibility(
        visible = headerCollapsed && (panels.active == null || panels.compact),
        modifier = Modifier.align(Alignment.TopCenter).padding(horizontal = horizontalPadding, vertical = Theme.Space.Small),
        enter = ColorOs17Motion.verticalBarEnter(reducedMotion, fromTop = true),
        exit = ColorOs17Motion.verticalBarExit(reducedMotion, toTop = true),
    ) {
        CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
            val pillShape = RoundedCornerShape(Theme.Radius.Pill)
            val pillWidth = if (wideContent) Modifier.widthIn(max = 720.dp).fillMaxWidth() else Modifier.fillMaxWidth()
            val outerBarWidthDp = (windowLayout.contentWidthDp - horizontalPadding.value.toInt() * 2)
                .let { if (wideContent) minOf(it, 720) else it }
            val collapsedMetrics = resolveCollapsedHeaderMetrics(
                barInnerWidthDp = outerBarWidthDp - 16,
                useTabletSideRail = windowLayout.useTabletSideRail,
            )
            AmbientGlassSurface(
                pillWidth.searchNeighbors(panels),
                shape = pillShape,
                lightResponse = false,
                style = CatalogGlassStyle.SCROLL,
            ) {
                // 采用三区叠放 Box，确保中间标题在任意片源名长度下始终光学绝对居中且不与两侧碰撞。
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 52.dp)
                        .background(Theme.Colors.Surface.copy(alpha = if (Theme.isDark) 0.14f else 0.24f))
                        .padding(horizontal = Theme.Space.Small),
                ) {
                    Row(
                        Modifier.align(Alignment.CenterStart)
                            .heightIn(min = Theme.Size.Touch)
                            .widthIn(max = collapsedMetrics.sourceMaxWidthDp.dp)
                            .capsuleAnchor(panels, HomePanel.SOURCES, slot = CapsuleAnchorSlots.HomeCompact)
                            .dampedJellyClickable(tier = JellyPressTier.COMPACT_FULL, cancelOnDrag = true, shape = pillShape) {
                                panels.openCompact(HomePanel.SOURCES)
                            }
                            .padding(horizontal = Theme.Space.Small),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                    ) {
                        if (collapsedMetrics.showLeadingBrand && collapsedMetrics.sourceMaxWidthDp >= 98 * density.fontScale) {
                            BrandIcon(Modifier.size(18.dp))
                        }
                        Box(
                            Modifier.size(5.dp)
                                .clip(RoundedCornerShape(Theme.Radius.Pill))
                                .background(currentSourceStatusColor),
                        )
                        AppText(currentSourceName, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                        AppIcon(Theme.IconPaths.ChevronDown, Modifier.size(13.dp), tint = Theme.Colors.Muted)
                    }
                    Box(
                        Modifier.align(Alignment.Center)
                            .padding(horizontal = collapsedMetrics.centerSafeHorizontalPaddingDp.dp)
                            .heightIn(min = Theme.Size.Touch)
                            .clip(pillShape)
                            .hapticClickable(pressScale = false) {
                                headerScrollScope.launch { state.gridState.animateScrollToItem(0) }
                            }
                            .padding(horizontal = Theme.Space.Small),
                        contentAlignment = Alignment.Center,
                    ) {
                        AppText(
                            if (state.query.isNotBlank()) state.query else "墨映",
                            style = Theme.Type.Title,
                            maxLines = 1,
                        )
                    }
                    if (collapsedMetrics.showTrailingActions) {
                        Row(
                            Modifier.align(Alignment.CenterEnd),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.capsuleAnchor(panels, HomePanel.SEARCH, slot = CapsuleAnchorSlots.HomeCompact)) {
                                IconAction("搜索影片", Theme.IconPaths.Search, { panels.openCompact(HomePanel.SEARCH) },
                                    jellyTier = JellyPressTier.COMPACT_FULL, cancelOnDrag = true)
                            }
                            Box(Modifier.capsuleAnchor(panels, HomePanel.APPEARANCE, slot = CapsuleAnchorSlots.HomeCompact)) {
                                IconAction("设置", Theme.IconPaths.Settings, { panels.openCompact(HomePanel.APPEARANCE) },
                                    jellyTier = JellyPressTier.COMPACT_FULL, cancelOnDrag = true)
                            }
                        }
                    }
                }
            }
        }
    }

    val refreshingPill = state.refreshRequested && state.loading
    val showPullPill = pullIndicatorOffset > 6f || refreshingPill
    AnimatedVisibility(
        visible = showPullPill,
        modifier = Modifier.align(Alignment.TopCenter).padding(top = Theme.Space.Medium),
        enter = ColorOs17Motion.scrimEnter(reducedMotion),
        exit = ColorOs17Motion.scrimExit(reducedMotion),
    ) {
        val pullFraction = (pullIndicatorOffset / refreshTriggerPx).coerceIn(0f, 1f)
        val spinAngleState: State<Float>? = if (refreshingPill && !reducedMotion) {
            rememberInfiniteTransition(label = "pull-refresh-spin").animateFloat(
                initialValue = 0f,
                targetValue = 360f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 820, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "pull-refresh-angle",
            )
        } else null
        CompositionLocalProvider(LocalGlassTuning provides panelGlass) {
            AmbientGlassSurface(
                Modifier.graphicsLayer {
                    val activeOffset = if (refreshingPill) 28.dp.toPx() else (pullIndicatorOffset * 0.42f - 8f).coerceAtLeast(0f)
                    alpha = if (refreshingPill) 1f else pullFraction.coerceIn(0.25f, 1f)
                    translationY = activeOffset
                },
                shape = RoundedCornerShape(Theme.Radius.Pill),
                lightResponse = false,
                style = CatalogGlassStyle.SCROLL,
            ) {
                val activeHighlight = pullArmed || refreshingPill
                Row(
                    Modifier.padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                ) {
                    AppIcon(
                        Theme.IconPaths.Refresh,
                        Modifier.size(Theme.Size.SmallIcon).graphicsLayer {
                            rotationZ = spinAngleState?.value ?: (pullFraction * 180f)
                        },
                        tint = if (activeHighlight) Theme.Colors.Accent else Theme.Colors.Secondary,
                    )
                    AppText(
                        when {
                            refreshingPill -> "正在刷新…"
                            pullArmed -> "松手刷新"
                            else -> "下拉刷新"
                        },
                        style = Theme.Type.Caption,
                        color = if (activeHighlight) Theme.Colors.Accent else Theme.Colors.Secondary,
                    )
                }
            }
        }
    }
    }
}

/**
 * 首页第一眼 2.1:1 电影银幕画幅续播 Hero 卡：
 * - 双层智能图幅适配（横版剧照全幅视差 / 无横图时虚化氛围底 + 右侧微倾 2:3 浮起圆角海报，永不切主角人脸）；
 * - 左上极简呼吸灯「● 续播」徽章 + 右下 48dp 独立阻尼果冻液态玻璃播放圆钮，支持长按唤起上下文菜单。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CinemaResumeHeroCard(
    movie: Movie,
    record: WatchHistory,
    loadingDeferred: Boolean,
    heroState: HeroTransitionState?,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
    pagerBadge: String? = null,
    pageOffsetProvider: () -> Float = { 0f },
    onLongClick: (() -> Unit)? = null,
    resumeLabel: String? = null,
    fixedHeight: Dp? = null,
) {
    val heroShape = RoundedCornerShape(24.dp)
    val rimBrush = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = if (Theme.isDark) 0.28f else 0.48f),
            Color.White.copy(alpha = 0.08f),
            Color.Black.copy(alpha = 0.22f),
        ),
    )
    val hasDistinctBackdrop = movie.backdrop.isNotBlank() && movie.backdrop != movie.poster
    val artwork = if (hasDistinctBackdrop) movie.backdrop else movie.poster
    val display = resolveHistoryDisplayState(record, movie.episodeCount)
    val watched = display.episodeFinished
    val fontScale = LocalDensity.current.fontScale
    val subtitle = resumeLabel ?: resolveResumeSubtitle(
        movie, record, compact = LocalWindowLayout.current.contentWidthDp < 390 || fontScale > 1.15f,
    )
    val progressFraction = display.visualProgress
    val haptics = LocalInteractionHaptics.current
    val cardInteraction = remember { MutableInteractionSource() }
    val launchPlayback = {
        heroState?.selectNextSlot("hero")
        onOpen()
    }

    val sizeModifier = if (fixedHeight != null) {
        modifier.height(fixedHeight)
    } else {
        modifier.fillMaxWidth().heightIn(min = (90 + 74 * fontScale).dp).aspectRatio(2.1f)
    }
    val heroTint = cinemaTint(movie.poster.ifBlank { movie.backdrop })
    val reducedMotion = LocalReducedMotion.current || !LocalPageActive.current || !LocalWindowInfo.current.isWindowFocused
    val pulseAlphaState: State<Float>? = if (reducedMotion) {
        null
    } else {
        val pulseTransition = rememberInfiniteTransition(label = "resume-live-dot")
        pulseTransition.animateFloat(
            initialValue = 0.42f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1_350),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "resume-dot-alpha",
        )
    }

    Box(
        sizeModifier
            .momoLedge(
                id = "home-resume-hero",
                kind = MomoLedgeKind.HERO_CARD,
                cornerRadius = 24.dp,
                allowPeekBehind = true,
                label = movie.title,
                movieId = movie.id,
                movieTitle = movie.title,
                movieGenres = movie.genres,
            )
            .appleFloatingShadow(heroShape, elevation = 20.dp)
            .clip(heroShape)
            .heroPosterAnchor(heroState, movie.id, slot = "hero", artwork = artwork, cornerRadius = 24.dp, hideWhileFlying = false)
            .background(Brush.linearGradient(listOf(heroTint, Color(0xFF0B0E17))))
            .combinedClickable(
                interactionSource = cardInteraction,
                indication = null,
                onClick = {
                    haptics.tap()
                    launchPlayback()
                },
                onLongClick = onLongClick?.let { handler ->
                    {
                        haptics.hold()
                        handler()
                    }
                },
            )
            .border(Theme.Space.Hairline, rimBrush, heroShape),
    ) {
        CinemaCardArtwork(
            movie = movie,
            shade = heroTint,
            loadingDeferred = loadingDeferred,
            pageOffsetProvider = pageOffsetProvider,
            floatingPosterHeightFraction = 0.74f,
            floatingPosterEndPadding = 16.dp,
            floatingPosterTiltDeg = 2.8f,
        )

        // 顶部单语义极简呼吸灯「● 续播」徽章 + 多剧轮播序号
        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().padding(Theme.Space.Medium),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                    .background(Color(0x6E0A101B))
                    .border(Theme.Space.Hairline, Color.White.copy(alpha = 0.24f), RoundedCornerShape(Theme.Radius.Pill))
                    .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Tiny),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    Modifier.size(7.dp)
                        .graphicsLayer { alpha = pulseAlphaState?.value ?: 1f }
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(Theme.Colors.Accent),
                )
                AppText(if (display.seriesFinished) "已看完" else if (watched) "继续追剧" else "续播", style = Theme.Type.Micro, color = Theme.Colors.OnMedia)
            }
            if (!pagerBadge.isNullOrBlank()) {
                Box(
                    Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(Color(0x6E0A101B))
                        .border(Theme.Space.Hairline, Color.White.copy(alpha = 0.22f), RoundedCornerShape(Theme.Radius.Pill))
                        .padding(horizontal = Theme.Space.Small, vertical = Theme.Space.Tiny),
                    contentAlignment = Alignment.Center,
                ) {
                    ResumePageDots(pagerBadge, Theme.Colors.OnMedia)
                }
            }
        }

        // 底部标题、进度轨与右下角 48dp 独立阻尼果冻液态玻璃播放圆钮
        Row(
            Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(Theme.Space.Large),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        ) {
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
            ) {
                AppText(movie.title, style = Theme.Type.Title, color = Theme.Colors.OnMedia, maxLines = if (fontScale > 1.2f) 1 else 2)
                AppText(
                    subtitle,
                    style = Theme.Type.NumericCaption,
                    color = Theme.Colors.MediaSecondary,
                    maxLines = 1,
                )
                val heroSkin = Theme.effectiveSliderSkin
                val heroAccent = Theme.Colors.Accent
                var heroFlow by remember(heroSkin, reducedMotion) { mutableFloatStateOf(0f) }
                LaunchedEffect(heroSkin, reducedMotion, progressFraction) {
                    if (reducedMotion || progressFraction <= 0.01f) {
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
                Modifier.size(48.dp)
                    .petObstacle().appleFloatingShadow(playShape, elevation = 12.dp)
                    .clip(playShape)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.White.copy(alpha = 0.34f),
                                Color.White.copy(alpha = 0.16f),
                            ),
                        ),
                    )
                    .border(0.9.dp, Color.White.copy(alpha = 0.50f), playShape)
                    .dampedJellyClickable(tier = JellyPressTier.LIGHT, cancelOnDrag = true, shape = playShape) {
                        launchPlayback()
                    }
                    .semantics {
                        role = Role.Button
                        contentDescription = "继续播放 ${movie.title}"
                    },
                contentAlignment = Alignment.Center,
            ) {
                AppIcon(Theme.IconPaths.Play, Modifier.size(21.dp).offset(x = 1.dp), tint = Theme.Colors.OnMedia, filled = true)
            }
        }
    }
}
