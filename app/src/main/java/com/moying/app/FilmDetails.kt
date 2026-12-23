package com.moying.app

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun relatedFilms(
    film: Movie,
    candidates: List<Movie>,
    feedback: RecommendationFeedbackSnapshot = RecommendationFeedbackSnapshot(),
): List<Movie> {
    val genres = metadataValues(film.genres).toSet()
    return candidates.asSequence()
        .filterNot { feedback.isDismissed(it) }
        .filter { it.id != film.id && it.recommendationTitleKey() != film.recommendationTitleKey() }
        .distinctBy { it.recommendationTitleKey() }
        .map { other ->
            val common = metadataValues(other.genres).count { it in genres }
            other to (common * 2 + if (film.category.isNotBlank() && other.category == film.category) 1 else 0)
        }
        .filter { it.second > 0 }
        .sortedByDescending { it.second }
        .take(10)
        .map { it.first }
        .toList()
}

private val CreditSplitRegex = Regex("""[,，、/|;；\n]+""")
private val CreditParenNoteRegex = Regex("""\s*[（(][^()（）]{1,48}[)）]\s*""")
private val CreditRoleSuffixRegex = Regex("""\s*(?:饰|饰演|配音)\s+.*$""")
private val CreditMiddleDotRegex = Regex("""[・•]""")
private val InvalidCreditLabels = setOf("未知", "内详", "不详", "暂无", "无", "n/a", "unknown")

/** 解析导演/主演字符串为去重、清洗角色注释且规范化间隔号的可点击芯片列表。 */
internal fun parseCreditNames(raw: String, limit: Int = 12): List<String> {
    val cleaned = raw.trim()
    if (cleaned.isEmpty() || limit <= 0) return emptyList()
    return cleaned.split(CreditSplitRegex)
        .asSequence()
        .map { token ->
            token.replace(CreditParenNoteRegex, " ")
                .replace(CreditRoleSuffixRegex, "")
                .replace(CreditMiddleDotRegex, "·")
                .trim()
        }
        .filter { token -> token.isNotEmpty() && token.lowercase() !in InvalidCreditLabels }
        .distinctBy { normalizeSearchToken(it).ifEmpty { it.lowercase() } }
        .take(limit)
        .toList()
}

/** 计算详情页滚动时顶部视差头图的收起进度（0 = 全展开，1 = 顶栏吸顶）。 */
internal fun computeDetailCollapseFraction(scrollPx: Float, collapseRangePx: Float): Float {
    if (collapseRangePx <= 1f) return 0f
    return (scrollPx / collapseRangePx).coerceIn(0f, 1f)
}

/**
 * Apple TV+ / Infuse 风格影片详情预播页：
 * - 全出血延伸至状态栏顶部的视差剧照/虚化氛围头图 + 悬浮 Clear 液态玻璃返回与跨源搜索圆钮；
 * - 吸顶滚动标题栏、醒目主播放宽胶囊 + 圆形液态玻璃快捷钮（收藏 / 分组 / 离线缓存 / 不感兴趣）；
 * - 支持线路预览、横向「选集速览」直接选集起播、可点击导演/演员芯片一键搜作品与相关推荐栈浏览。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FilmDetails(
    first: Movie,
    repository: TvBoxMovieRepository,
    state: HomeState,
    hero: HeroTransitionState,
    dismiss: () -> Unit,
    play: (Movie) -> Unit,
    playEpisode: ((Movie, Int, String?) -> Unit)? = null,
    onManageCollections: ((Movie) -> Unit)? = null,
    onNotInterested: ((Movie) -> Unit)? = null,
    onSearchPerson: ((String) -> Unit)? = null,
    onSearchOtherSources: ((Movie) -> Unit)? = null,
    offlineCache: OfflineCacheManager? = null,
    onNotice: ((String) -> Unit)? = null,
    feedback: RecommendationFeedbackSnapshot = RecommendationFeedbackSnapshot(),
) {
    val stack = remember(first.id) { mutableStateListOf(first) }
    val current = stack.last()
    val goBack = { if (stack.size > 1) { stack.removeAt(stack.lastIndex); Unit } else dismiss() }
    BackHandler(onBack = goBack)

    key(current.id) {
        var movie by remember { mutableStateOf(repository.getMovie(current.id) ?: current) }
        var routes by remember { mutableStateOf(repository.getPlaybackRoutes(current.id)) }
        var ready by remember { mutableStateOf(routes.isNotEmpty()) }
        var retry by remember { mutableIntStateOf(0) }
        var failed by remember { mutableStateOf(false) }

        LaunchedEffect(retry) {
            if (!ready) {
                failed = false
                try {
                    val loaded = withContext(Dispatchers.IO) { repository.ensureMovieDetailLoaded(current.id) }
                    routes = loaded
                    ready = loaded.isNotEmpty()
                    movie = repository.getMovie(current.id) ?: current
                    failed = !ready
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (_: Exception) {
                    failed = true
                }
            }
        }

        val candidates = state.movies.toList()
        val favorites = repository.favorites
        val suggestions = remember(movie, candidates, favorites, feedback) {
            relatedFilms(movie, candidates.take(100) + favorites.take(32), feedback)
        }
        val record = repository.historyFor(movie.id)
        var selectedRouteId by remember(movie.id, routes) {
            mutableStateOf(
                record?.routeId?.takeIf { rid -> routes.any { it.id == rid } }
                    ?: routes.firstOrNull()?.id.orEmpty(),
            )
        }
        val activeRoute = routes.firstOrNull { it.id == selectedRouteId } ?: routes.firstOrNull()
        val episodes = activeRoute?.episodes.orEmpty()
        val target = remember(routes, selectedRouteId, record) {
            val resolved = detailPlaybackTarget(routes, selectedRouteId, record)
            if (resolved != null && resolved.resume == null && activeRoute != null) {
                val last = repository.latestFor(movie.id)
                val mapped = last?.let { prior -> repository.getMovie(prior.movieId)?.let { original ->
                    projectHistory(prior, original, repository.getPlaybackRoutes(original.id), movie, listOf(activeRoute))
                } }
                detailPlaybackTarget(routes, selectedRouteId, mapped) ?: resolved
            } else resolved
        }
        val offlineState = offlineCache?.state
        val isFavorite = repository.isFavorite(movie.id)

        val directors = remember(movie.director) { parseCreditNames(movie.director, limit = 4) }
        val actors = remember(movie.cast) { parseCreditNames(movie.cast, limit = 10) }
        val genreList = remember(movie.genres) { metadataValues(movie.genres).distinct().take(4) }

        val reduced = LocalReducedMotion.current
        val windowLayout = LocalWindowLayout.current
        val wide = windowLayout.isWide
        val density = LocalDensity.current
        val scrollState = rememberScrollState()
        val collapseRangePx = with(density) { (if (wide) 240.dp else 220.dp).toPx() }
        val entrance = remember { Animatable(if (reduced) 1f else 0f) }
        LaunchedEffect(Unit) { entrance.animateTo(1f, AppleMotion.floatSmooth(reduced)) }

        val tint = cinemaTint(movie.poster)
        val base = Theme.Colors.Background
        val posterShape = RoundedCornerShape(18.dp)
        val hasDistinctBackdrop = movie.backdrop.isNotBlank() && movie.backdrop != movie.poster

        fun triggerDownloadTargetEpisode() {
            val manager = offlineCache ?: return
            val route = activeRoute
            if (route == null || route.episodes.isEmpty()) {
                onNotice?.invoke("暂无可离线缓存的直链剧集")
                return
            }
            val targetEp = target?.episode ?: return
            val directUrl = targetEp.url.trim()
            if (directUrl.isBlank() || targetEp.resolver != null) {
                onNotice?.invoke("当前线路为动态解析源，请进入播放页解析后缓存")
                return
            }
            val msg = manager.enqueue(
                listOf(
                    OfflineRequest(
                        movie = movie,
                        routeId = route.id,
                        routeName = route.name,
                        routeEpisodeCount = route.episodes.size,
                        episode = targetEp,
                        url = directUrl,
                    ),
                ),
            )
            onNotice?.invoke(msg)
        }

        Box(
            Modifier.fillMaxSize()
                .background(base)
                .semantics { paneTitle = movie.title }
                .pointerInput(Unit) {
                    awaitPointerEventScope { while (true) awaitPointerEvent() }
                },
        ) {
            // 1. 全出血视差影院剧照背景层（延伸至状态栏顶部，随滚动以 0.45x 视差上移并渐隐，零重组）
            Box(
                Modifier.fillMaxWidth()
                    .height(if (wide) 388.dp else 366.dp)
                    .clip(androidx.compose.ui.graphics.RectangleShape)
                    .graphicsLayer {
                        val scroll = scrollState.value.toFloat()
                        val collapse = computeDetailCollapseFraction(scroll, collapseRangePx)
                        translationY = -scroll * 0.45f
                        alpha = (1f - collapse * 0.62f).coerceIn(0.25f, 1f)
                    }
                    .background(Brush.verticalGradient(listOf(tint, base))),
            ) {
                val heroImage = if (hasDistinctBackdrop) movie.backdrop else movie.poster
                if (heroImage.isNotBlank()) {
                    val blurMod = if (!hasDistinctBackdrop && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        Modifier.blur(26.dp, BlurredEdgeTreatment.Unbounded)
                    } else Modifier
                    AssetImage(
                        heroImage,
                        movie.title,
                        Modifier.matchParentSize()
                            .then(blurMod)
                            .graphicsLayer {
                                if (!hasDistinctBackdrop) {
                                    scaleX = 1.24f
                                    scaleY = 1.24f
                                    alpha = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 0.56f else 0.34f
                                } else {
                                    alpha = 0.72f
                                }
                            },
                        contentScale = ContentScale.Crop,
                        alignment = BiasAlignment(0f, -0.18f),
                    )
                }
                // 顶部暗角保状态栏白字清晰，底部无缝溶入页面背景
                Box(
                    Modifier.matchParentSize().background(
                        Brush.verticalGradient(
                            0f to Color(0x88060A12),
                            0.32f to tint.copy(alpha = 0.32f),
                            0.74f to base.copy(alpha = 0.78f),
                            1f to base,
                        ),
                    ),
                )
            }

            // 2. 主纵向滚动内容区
            Column(
                Modifier.fillMaxSize()
                    .graphicsLayer {
                        alpha = entrance.value
                        translationY = 18.dp.toPx() * (1f - entrance.value)
                    }
                    .verticalScroll(scrollState)
                    .navigationBarsPadding(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val contentWidthMod = if (wide) {
                    Modifier.widthIn(max = 760.dp).fillMaxWidth()
                } else {
                    Modifier.fillMaxWidth()
                }

                // 头图前景：悬浮 2:3 立体海报 + 居中片名 + 分级元数据标签
                Column(
                    contentWidthMod.statusBarsPadding().padding(horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(58.dp))
                    Box(
                        Modifier.width(if (wide) 168.dp else 154.dp)
                            .aspectRatio(Theme.Size.CoverAspect)
                            .appleFloatingShadow(posterShape, elevation = 22.dp)
                            .clip(posterShape)
                            .background(Theme.Colors.PosterFallback)
                            .border(0.85.dp, Color.White.copy(alpha = 0.32f), posterShape)
                            .heroPosterAnchor(hero, movie.id, slot = "details", artwork = movie.poster, cornerRadius = 18.dp),
                    ) {
                        AssetImage(
                            movie.poster,
                            movie.title,
                            Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop,
                            alignment = HeroPosterAlignment,
                            placeholder = { CinemaStandIn(movie.id) },
                        )
                    }
                    Spacer(Modifier.height(20.dp))
                    AppText(
                        movie.title,
                        modifier = Modifier.graphicsLayer {
                            // 主标题靠近吸顶栏时交给紧凑标题，避免两份片名重叠。
                            val collapse = computeDetailCollapseFraction(scrollState.value.toFloat(), collapseRangePx)
                            alpha = ((1f - collapse) / .18f).coerceIn(0f, 1f)
                        },
                        style = Theme.Type.PageTitle.copy(textAlign = TextAlign.Center),
                        color = Theme.Colors.Text,
                        maxLines = 3,
                    )
                    Spacer(Modifier.height(10.dp))

                    val scoreText = homePosterScore(movie.score)
                    val statusText = homePosterStatus(movie.status)
                    val baseMeta = listOf(movie.year, movie.region, statusText).filter { it.isNotBlank() }.joinToString(" · ")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (scoreText.isNotBlank()) {
                            Box(
                                Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                                    .background(Color(0x28FFD166))
                                    .border(Theme.Space.Hairline, Color(0x66FFD166), RoundedCornerShape(Theme.Radius.Pill))
                                    .padding(horizontal = 9.dp, vertical = 3.dp),
                            ) {
                                AppText(
                                    "★ $scoreText",
                                    style = Theme.Type.NumericMicro,
                                    color = if (Theme.isDark) Color(0xFFFFD166) else Color(0xFF754300),
                                )
                            }
                        }
                        if (baseMeta.isNotBlank()) {
                            Box(
                                Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                                    .background(Theme.Glass.FieldFill)
                                    .padding(horizontal = 10.dp, vertical = 3.dp),
                            ) {
                                AppText(baseMeta, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 1)
                            }
                        }
                        genreList.forEach { genre ->
                            Box(
                                Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                                    .background(Theme.Colors.AccentSurface.copy(alpha = if (Theme.isDark) 0.42f else 0.56f))
                                    .padding(horizontal = 9.dp, vertical = 3.dp),
                            ) {
                                AppText(genre, style = Theme.Type.Micro, color = Theme.Colors.Accent, maxLines = 1)
                            }
                        }
                    }
                }

                // 主操作区与详情内容块
                Column(
                    contentWidthMod.padding(horizontal = 20.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                ) {
                    // 主播放宽胶囊 + 圆形液态玻璃副按钮组（收藏 / 分组 / 缓存 / 换源 / 不感兴趣）
                    val playLabel = when {
                        failed -> "重新获取线路"
                        !ready -> "正在载入影片…"
                        target == null -> "此线路暂无剧集"
                        target.resume != null && target.resume.positionMillis > 0 ->
                            "继续播放 · ${target.episode.name.ifBlank { episodeLabel(movie, target.episode.number) }} ${formatTime(target.resume.positionMillis)}"
                        episodes.size > 1 -> "播放 · ${target.episode.name.ifBlank { "第${target.episode.number}集" }}"
                        else -> "立即播放"
                    }
                    val onPrimaryPlay: () -> Unit = {
                        if (failed) {
                            retry++
                        } else {
                            hero.selectNextSlot("details")
                            if (target != null && playEpisode != null) {
                                playEpisode(movie, target.episode.number, target.route.id)
                            } else {
                                play(movie)
                            }
                        }
                    }
                    val targetDownloadEp = target?.episode
                    val downloadState = if (activeRoute != null && targetDownloadEp != null) {
                        offlineState?.recordFor(ContentCacheKey.root(movie.id, activeRoute.id, targetDownloadEp.number))
                    } else null
                    val cachedOrBusy = downloadState != null &&
                        (downloadState.status == OfflineStatus.COMPLETED ||
                            downloadState.status == OfflineStatus.DOWNLOADING ||
                            downloadState.status == OfflineStatus.QUEUED)

                    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        ActionButton(
                            label = playLabel,
                            onClick = onPrimaryPlay,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 50.dp),
                            enabled = (ready && target != null) || failed,
                        )
                        if (ready) {
                            FlowRow(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                            ) {
                                DetailGlassCircleAction(
                                    label = if (isFavorite) "已收藏" else "收藏",
                                    iconPath = Theme.IconPaths.Bookmark,
                                    active = isFavorite,
                                    filledIcon = isFavorite,
                                    onClick = {
                                        val nextFav = !isFavorite
                                        repository.setFavorite(movie, nextFav)
                                        onNotice?.invoke(if (nextFav) "已加入收藏" else "已取消收藏")
                                    },
                                )
                                if (onManageCollections != null) {
                                    DetailGlassCircleAction(
                                        label = "分组",
                                        iconPath = Theme.IconPaths.Library,
                                        onClick = { onManageCollections(movie) },
                                    )
                                }
                                if (offlineCache != null) {
                                    DetailGlassCircleAction(
                                        label = when (downloadState?.status) {
                                            OfflineStatus.COMPLETED -> "已缓存"
                                            OfflineStatus.DOWNLOADING, OfflineStatus.QUEUED -> "缓存中"
                                            else -> "缓存"
                                        },
                                        iconPath = Theme.IconPaths.Download,
                                        active = cachedOrBusy,
                                        onClick = ::triggerDownloadTargetEpisode,
                                    )
                                }
                                if (onSearchOtherSources != null) {
                                    DetailGlassCircleAction(
                                        label = "搜同片",
                                        iconPath = Theme.IconPaths.Search,
                                        onClick = { onSearchOtherSources(movie) },
                                    )
                                }
                                if (onNotInterested != null) {
                                    DetailGlassCircleAction(
                                        label = "不感兴趣",
                                        iconPath = Theme.IconPaths.Close,
                                        destructive = true,
                                        onClick = {
                                            onNotInterested(movie)
                                            dismiss()
                                        },
                                    )
                                }
                            }
                        }
                    }

                    // 横向「选集速览」（支持多线路切换 + 直接挑任意集起播 + 缓存绿点标识）
                    if (ready && (episodes.size > 1 || routes.size > 1)) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                AppText("选集速览", style = Theme.Type.Section)
                                AppText(
                                    buildString {
                                        append("共 ${episodes.size} 集")
                                        target?.resume?.let { append(" · 上次 ${episodeLabel(movie, it.displayEpisode)}") }
                                    },
                                    style = Theme.Type.Caption,
                                    color = Theme.Colors.Secondary,
                                )
                            }
                            if (routes.size > 1) {
                                val routeItems = remember(routes) { routes.map { SlidingPillItem(it.id, it.name) } }
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                                    AmbientGlassSurface(
                                        shape = RoundedCornerShape(Theme.Radius.Pill),
                                        lightResponse = false,
                                        style = CatalogGlassStyle.SCROLL,
                                    ) {
                                        SlidingGlassPillRow(
                                            items = routeItems,
                                            selectedId = activeRoute?.id.orEmpty(),
                                            onSelect = { selectedRouteId = it },
                                            textStyle = Theme.Type.Caption,
                                            compactWrap = true,
                                            minItemHeight = Theme.Size.Touch,
                                            itemHorizontalPadding = Theme.Space.Medium,
                                        )
                                    }
                                }
                            }
                            val episodeListState = rememberLazyListState()
                            LaunchedEffect(activeRoute?.id, target?.episode?.number) {
                                val currentIdx = episodes.indexOfFirst { it.number == target?.episode?.number }
                                if (episodes.isNotEmpty()) episodeListState.scrollToItem((currentIdx - 1).coerceAtLeast(0))
                            }
                            LazyRow(
                                state = episodeListState,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                contentPadding = PaddingValues(vertical = 2.dp),
                            ) {
                                items(episodes, key = { "${activeRoute?.id}:${it.number}" }) { ep ->
                                    val isCurrentEp = target?.episode?.number == ep.number
                                    val epCache = activeRoute?.let { r ->
                                        offlineState?.recordFor(ContentCacheKey.root(movie.id, r.id, ep.number))
                                    }
                                    val epCached = epCache?.status == OfflineStatus.COMPLETED
                                    val epShape = RoundedCornerShape(14.dp)
                                    AmbientGlassSurface(
                                        shape = epShape,
                                        tint = if (isCurrentEp) Theme.Colors.AccentSurface else Theme.Glass.FieldFill,
                                        lightResponse = false,
                                        style = CatalogGlassStyle.SCROLL,
                                        pressDeformation = true,
                                        pressTier = JellyPressTier.LIGHT,
                                    ) {
                                        Box(
                                            Modifier.widthIn(min = 68.dp, max = 128.dp)
                                                .heightIn(min = Theme.Size.Touch)
                                                .clip(epShape)
                                                .then(
                                                    if (isCurrentEp) {
                                                        Modifier.border(Theme.Space.Hairline, Theme.Colors.Accent.copy(alpha = 0.48f), epShape)
                                                    } else Modifier,
                                                )
                                                .hapticClickable {
                                                    hero.selectNextSlot("details")
                                                    if (playEpisode != null) {
                                                        playEpisode(movie, ep.number, activeRoute?.id)
                                                    } else {
                                                        play(movie)
                                                    }
                                                }
                                                .semantics {
                                                    role = Role.Button
                                                    selected = isCurrentEp
                                                    if (epCached) stateDescription = "已缓存"
                                                }
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            ) {
                                                if (isCurrentEp) {
                                                    AppIcon(Theme.IconPaths.Play, Modifier.size(10.dp), tint = Theme.Colors.Accent, filled = true)
                                                }
                                                AppText(
                                                    ep.name.ifBlank { "第${ep.number}集" },
                                                    style = Theme.Type.Caption,
                                                    color = if (isCurrentEp) Theme.Colors.Accent else Theme.Colors.Text,
                                                    maxLines = 1,
                                                )
                                                if (epCached) {
                                                    Box(
                                                        Modifier.size(6.dp)
                                                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                                                            .background(Theme.Colors.Success),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 剧情简介
                    if (movie.synopsis.isNotBlank()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            AppText("剧情简介", style = Theme.Type.Section)
                            PlayerSynopsis(movie.id, movie.synopsis)
                        }
                    }

                    // 可点击导演与主演芯片（轻点直接搜索该演职员全部作品）
                    if (directors.isNotEmpty() || actors.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                AppText("演职员", style = Theme.Type.Section)
                                if (onSearchPerson != null) {
                                    AppText("轻点搜作品", style = Theme.Type.Micro, color = Theme.Colors.Muted)
                                }
                            }
                            val creditsScroll = rememberScrollState()
                            Row(
                                Modifier.fillMaxWidth()
                                    .horizontalScrollEdgeFade(creditsScroll, fadeWidth = 18.dp)
                                    .horizontalScroll(creditsScroll),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                directors.forEach { name ->
                                    CreditPersonChip(
                                        name = name,
                                        roleBadge = "导演",
                                        onClick = onSearchPerson?.let { search -> { search(name) } },
                                    )
                                }
                                actors.forEach { name ->
                                    CreditPersonChip(
                                        name = name,
                                        roleBadge = null,
                                        onClick = onSearchPerson?.let { search -> { search(name) } },
                                    )
                                }
                            }
                        }
                    }

                    // 相关推荐
                    if (suggestions.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            AppText("相关推荐", style = Theme.Type.Section)
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                items(suggestions, key = { it.id }) { other ->
                                    val recScore = PosterBadgePolicy.displayPosterScore(other.score)
                                    val recShape = RoundedCornerShape(14.dp)
                                    Column(
                                        Modifier.width(108.dp)
                                            .hapticClickable {
                                                if (stack.size >= 12) stack.removeAt(1)
                                                stack.add(other)
                                            },
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Box(
                                            Modifier.fillMaxWidth()
                                                .aspectRatio(Theme.Size.CoverAspect)
                                                .clip(recShape)
                                                .background(Theme.Colors.PosterFallback)
                                                .border(Theme.Space.Hairline, Color.White.copy(alpha = 0.20f), recShape),
                                        ) {
                                            AssetImage(
                                                other.poster,
                                                other.title,
                                                Modifier.fillMaxSize(),
                                                alignment = HeroPosterAlignment,
                                            )
                                            if (recScore.isNotBlank()) {
                                                Box(
                                                    Modifier.align(Alignment.TopStart)
                                                        .padding(5.dp)
                                                        .clip(RoundedCornerShape(6.dp))
                                                        .background(Color(0xB8090C12))
                                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                                                ) {
                                                    AppText("★ $recScore", style = Theme.Type.NumericMicro, color = Color(0xFFFFD166))
                                                }
                                            }
                                        }
                                        AppText(other.title, style = Theme.Type.Caption, maxLines = 2)
                                    }
                                }
                            }
                        }
                    }

                    // 净化后的片源出处（绝不裸露原始 content:// 或带 token 链接）
                    val cleanSource = SourceCreditFormatter.formatForDisplay(movie.sourceCredit)
                    if (cleanSource.isNotBlank()) {
                        AppText(
                            cleanSource,
                            style = Theme.Type.Micro,
                            color = Theme.Colors.Muted,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                    Spacer(Modifier.height(22.dp))
                }
            }

            // 3. 吸顶动态渐变顶栏 + Clear 液态玻璃返回与同片跨源搜索圆钮
            Box(Modifier.fillMaxWidth().align(Alignment.TopCenter)) {
                Box(
                    Modifier.matchParentSize()
                        .graphicsLayer {
                            val collapse = computeDetailCollapseFraction(scrollState.value.toFloat(), collapseRangePx)
                            alpha = ((collapse - 0.55f) / 0.45f).coerceIn(0f, 1f)
                        }
                        .background(
                            Brush.verticalGradient(
                                0f to base,
                                0.88f to base,
                                1f to base.copy(alpha = .96f),
                            ),
                        ),
                )
                Box(
                    Modifier.fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    val btnShape = RoundedCornerShape(Theme.Radius.Pill)
                    val barCollapsed by remember(collapseRangePx) {
                        derivedStateOf { computeDetailCollapseFraction(scrollState.value.toFloat(), collapseRangePx) > 0.55f }
                    }
                    val lightScrolled = barCollapsed && !Theme.isDark
                    val topIconTint = if (lightScrolled) Theme.Colors.Text else Color.White
                    val topBtnFill = if (lightScrolled) Theme.Glass.Fill else Color.White.copy(alpha = if (Theme.isDark) 0.16f else 0.24f)
                    val topBtnRim = if (lightScrolled) Theme.Colors.Border.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.30f)
                    AmbientGlassSurface(
                        Modifier.align(Alignment.CenterStart)
                            .border(0.75.dp, topBtnRim, btnShape),
                        shape = btnShape,
                        tint = topBtnFill,
                        style = CatalogGlassStyle.SCROLL,
                        pressDeformation = true,
                        pressTier = JellyPressTier.LIGHT,
                    ) {
                        IconAction("返回", Theme.IconPaths.Back, goBack, tint = topIconTint, jelly = false)
                    }
                    AppText(
                        movie.title,
                        style = Theme.Type.Title,
                        color = Theme.Colors.Text,
                        maxLines = 1,
                        modifier = Modifier.align(Alignment.Center)
                            .padding(horizontal = 60.dp)
                            .graphicsLayer {
                                val collapse = computeDetailCollapseFraction(scrollState.value.toFloat(), collapseRangePx)
                                alpha = ((collapse - 0.68f) / 0.32f).coerceIn(0f, 1f)
                            },
                    )
                    if (onSearchOtherSources != null) {
                        AmbientGlassSurface(
                            Modifier.align(Alignment.CenterEnd)
                                .border(0.75.dp, topBtnRim, btnShape),
                            shape = btnShape,
                            tint = topBtnFill,
                            style = CatalogGlassStyle.SCROLL,
                            pressDeformation = true,
                            pressTier = JellyPressTier.LIGHT,
                        ) {
                            IconAction(
                                "跨源搜索同名影片",
                                Theme.IconPaths.Search,
                                { onSearchOtherSources(movie) },
                                tint = topIconTint,
                                jelly = false,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailGlassCircleAction(
    label: String,
    iconPath: String,
    active: Boolean = false,
    filledIcon: Boolean = false,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val circleShape = RoundedCornerShape(Theme.Radius.Pill)
    val tintColor = when {
        destructive -> Theme.Colors.Danger
        active -> Theme.Colors.Accent
        else -> Theme.Colors.Text
    }
    val surfaceTint = when {
        destructive -> Theme.Colors.Danger.copy(alpha = if (Theme.isDark) 0.16f else 0.12f)
        active -> Theme.Colors.AccentSurface
        else -> Theme.Glass.Fill
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        AmbientGlassSurface(
            Modifier.size(Theme.Size.Touch)
                .border(
                    Theme.Space.Hairline,
                    when {
                        destructive -> Theme.Colors.Danger.copy(alpha = 0.36f)
                        active -> Theme.Colors.Accent.copy(alpha = 0.44f)
                        else -> Theme.Colors.Border.copy(alpha = if (Theme.isDark) 0.36f else 0.48f)
                    },
                    circleShape,
                ),
            shape = circleShape,
            tint = surfaceTint,
            lightResponse = false,
            style = CatalogGlassStyle.SCROLL,
            pressDeformation = true,
            pressTier = JellyPressTier.LIGHT,
        ) {
            Box(
                Modifier.fillMaxSize()
                    .clip(circleShape)
                    .hapticClickable(onClick = onClick)
                    .semantics {
                        role = Role.Button
                        contentDescription = label
                    },
                contentAlignment = Alignment.Center,
            ) {
                AppIcon(iconPath, Modifier.size(20.dp), tint = tintColor, filled = filledIcon)
            }
        }
        AppText(
            label,
            style = Theme.Type.Micro,
            color = if (active || destructive) tintColor else Theme.Colors.Secondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun CreditPersonChip(
    name: String,
    roleBadge: String?,
    onClick: (() -> Unit)?,
) {
    val shape = RoundedCornerShape(Theme.Radius.Pill)
    AmbientGlassSurface(
        shape = shape,
        tint = Theme.Glass.FieldFill,
        lightResponse = false,
        style = CatalogGlassStyle.SCROLL,
        pressDeformation = onClick != null,
        pressTier = JellyPressTier.LIGHT,
    ) {
        Row(
            Modifier.heightIn(min = 38.dp)
                .clip(shape)
                .then(
                    if (onClick != null) {
                        Modifier.hapticClickable(onClick = onClick).semantics {
                            role = Role.Button
                            contentDescription = "搜索 $name 的作品"
                        }
                    } else Modifier,
                )
                .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.XSmall),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (!roleBadge.isNullOrBlank()) {
                AppText(roleBadge, style = Theme.Type.Micro, color = Theme.Colors.Accent)
            }
            AppText(name, style = Theme.Type.Caption, color = Theme.Colors.Text, maxLines = 1)
            if (onClick != null) {
                AppIcon(Theme.IconPaths.Search, Modifier.size(12.dp), tint = Theme.Colors.Muted)
            }
        }
    }
}
