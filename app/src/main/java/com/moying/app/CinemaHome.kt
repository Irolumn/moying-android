package com.moying.app

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.absoluteValue
import kotlinx.coroutines.launch

internal const val CinemaInfiniteVirtualPages = 20_000

/** 计算无限循环轮播的中间对齐起始页，使首帧落在索引 0 且左右双向均可无限平滑滑动。 */
internal fun resolveInfiniteCarouselStartPage(
    itemCount: Int,
    virtualCount: Int = CinemaInfiniteVirtualPages,
): Int {
    if (itemCount <= 1) return 0
    val mid = virtualCount / 2
    return mid - (mid % itemCount)
}

/** 将虚拟页号稳定映射到 `[0, itemCount)` 真实片单索引，支持双向任意滑动。 */
internal fun resolveInfiniteCarouselIndex(virtualPage: Int, itemCount: Int): Int {
    if (itemCount <= 1) return 0
    return Math.floorMod(virtualPage, itemCount)
}

/** 计算无限轮播中点击指示点跳转的最短步长（如 4 -> 0 向前 +1 而非倒退回滚 4 帧）。 */
internal fun resolveShortestCarouselDelta(
    currentRealIndex: Int,
    targetRealIndex: Int,
    itemCount: Int,
): Int {
    if (itemCount <= 1) return 0
    val forward = Math.floorMod(targetRealIndex - currentRealIndex, itemCount)
    val backward = forward - itemCount
    return if (forward <= -backward) forward else backward
}

/** 统一生成续播副标题（含已看与剩余时长），同时服务 2.1:1 Hero 大卡与紧凑续播条。 */
internal fun resolveResumeSubtitle(movie: Movie, record: WatchHistory, compact: Boolean = false): String {
    val display = resolveHistoryDisplayState(record, movie.episodeCount)
    val ep = episodeLabel(movie, record.displayEpisode)
    val remainingMillis = (record.durationMillis - record.positionMillis).coerceAtLeast(0L)
    return when {
        display.seriesFinished -> "$ep · 已看完"
        display.episodeFinished -> "$ep · 本集已看完"
        compact && remainingMillis > 0L -> "$ep · 剩 ${formatTime(remainingMillis)}"
        record.durationMillis > record.positionMillis && remainingMillis > 0L ->
            "$ep · 已看 ${formatTime(record.positionMillis)} · 剩 ${formatTime(remainingMillis)}"
        else -> "$ep · 已看 ${formatTime(record.positionMillis)}"
    }
}

@Composable
internal fun cinemaTint(source: String): Color {
    val context = LocalContext.current.applicationContext
    val tint by produceState(PosterColorExtractor.peek(source), source) {
        value = PosterColorExtractor.extract(context, source)
    }
    return lerp(tint ?: Theme.Colors.Accent, Color(0xFF071020), .56f)
}

/**
 * 影院级双层图幅自适应背景：
 * - 有独立横版剧照时铺满全画幅并带轻微水平视差；
 * - 仅有竖版海报时改用「GPU 虚化氛围色底 + 右侧微倾 2:3 浮起圆角海报」，彻底杜绝硬裁切掉主角头脸。
 */
@Composable
internal fun BoxScope.CinemaCardArtwork(
    movie: Movie,
    shade: Color,
    loadingDeferred: Boolean = false,
    pageOffsetProvider: () -> Float = { 0f },
    floatingPosterHeightFraction: Float = 0.78f,
    floatingPosterEndPadding: Dp = 18.dp,
    floatingPosterTiltDeg: Float = 3.0f,
) {
    val reduced = LocalReducedMotion.current
    val hasDistinctBackdrop = movie.backdrop.isNotBlank() && movie.backdrop != movie.poster
    if (hasDistinctBackdrop) {
        AssetImage(
            movie.backdrop,
            movie.title,
            Modifier.matchParentSize().clearAndSetSemantics { }.graphicsLayer {
                val offset = if (reduced) 0f else pageOffsetProvider().coerceIn(-1.2f, 1.2f)
                val baseScale = 1.07f
                scaleX = baseScale
                scaleY = baseScale
                translationX = -offset * size.width * 0.16f
            },
            contentScale = ContentScale.Crop,
            alignment = BiasAlignment(0f, -0.18f),
            placeholder = { CinemaStandIn(movie.id) },
            loadingDeferred = loadingDeferred,
        )
        Box(
            Modifier.matchParentSize().background(
                Brush.horizontalGradient(
                    0f to Color(0xB3060A12),
                    0.56f to Color(0x92060A12),
                    1f to Color.Transparent,
                ),
            ),
        )
    } else {
        if (movie.poster.isNotBlank()) {
            // 底层：虚化取色氛围铺底，营造与影片同色系的影院光晕
            val blurMod = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                Modifier.blur(26.dp, BlurredEdgeTreatment.Unbounded)
            } else Modifier
            AssetImage(
                movie.poster,
                movie.title,
                Modifier.matchParentSize().clearAndSetSemantics { }
                    .then(blurMod)
                    .graphicsLayer {
                        val offset = if (reduced) 0f else pageOffsetProvider().coerceIn(-1.2f, 1.2f)
                        scaleX = 1.24f
                        scaleY = 1.24f
                        translationX = -offset * size.width * 0.10f
                        alpha = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 0.42f else 0.20f
                    },
                contentScale = ContentScale.Crop,
                loadingDeferred = loadingDeferred,
            )
            Box(
                Modifier.matchParentSize().background(
                    Brush.horizontalGradient(
                        0f to shade.copy(alpha = 0.94f),
                        0.50f to shade.copy(alpha = 0.78f),
                        1f to shade.copy(alpha = 0.34f),
                    ),
                ),
            )
        }
        // 右侧限宽，避免窄屏与大字号时海报覆盖片名。
        val posterShape = RoundedCornerShape(14.dp)
        Box(
            Modifier.align(Alignment.CenterEnd).fillMaxWidth(.36f)
                .padding(end = floatingPosterEndPadding).fillMaxHeight(floatingPosterHeightFraction),
            contentAlignment = Alignment.CenterEnd,
        ) {
            Box(
                Modifier.aspectRatio(Theme.Size.CoverAspect, matchHeightConstraintsFirst = true)
                    .graphicsLayer {
                        val offset = if (reduced) 0f else pageOffsetProvider().coerceIn(-1.2f, 1.2f)
                        val focus = (1f - offset.absoluteValue * 0.10f).coerceIn(0.86f, 1f)
                        scaleX = focus
                        scaleY = focus
                        rotationZ = floatingPosterTiltDeg - offset * 4.5f
                        translationX = -offset * 26.dp.toPx()
                    }
                    .appleFloatingShadow(posterShape, elevation = 16.dp)
                    .clip(posterShape)
                    .background(Theme.Colors.PosterFallback)
                    .border(0.75.dp, Color.White.copy(alpha = 0.32f), posterShape),
            ) {
                AssetImage(
                    movie.poster,
                    movie.title,
                    Modifier.fillMaxSize().clearAndSetSemantics { },
                    contentScale = ContentScale.Crop,
                    alignment = HeroPosterAlignment,
                    loadingDeferred = loadingDeferred,
                    placeholder = { CinemaStandIn(movie.id) },
                )
            }
        }
    }
    Box(
        Modifier.matchParentSize().background(
            Brush.verticalGradient(
                0f to Color(0x71060A12),
                0.38f to Color(0x06060A12),
                0.72f to Color(0x6805080F),
                1f to Color(0xC904070D),
            ),
        ),
    )
}

/**
 * Apple TV+ 风格影院聚光灯无限轮播：
 * - 借鉴 `grigorevmp/CarouselCompose` 与 SwiftUI Parallax Carousel：支持双向无缝无限循环，末页回首页平滑前滑不再倒带；
 * - 背景剧照/浮起海报与前景文字采用双层反向微视差；
 * - 外置固定底部胶囊指示条内嵌自动轮播进度填充，并支持轻点圆点按最短路径直达。
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CinemaSpotlight(
    films: List<Movie>,
    library: TvBoxMovieRepository? = null,
    onPlay: ((Movie, WatchHistory?) -> Unit)? = null,
    onOpenIssue: (() -> Unit)? = null,
    idle: Boolean,
    wide: Boolean,
    heroState: HeroTransitionState? = null,
    onLongClick: ((Movie) -> Unit)? = null,
    open: (Movie) -> Unit,
) {
    if (films.isEmpty()) return
    val infiniteLoop = films.size > 1
    val virtualCount = if (infiniteLoop) CinemaInfiniteVirtualPages else films.size
    val initialPage = remember(films.size) { resolveInfiniteCarouselStartPage(films.size, virtualCount) }
    val pager = key(films.size) { rememberPagerState(initialPage = initialPage) { virtualCount } }
    val dragging by pager.interactionSource.collectIsDraggedAsState()
    val reduced = LocalReducedMotion.current
    val haptics = LocalInteractionHaptics.current
    val scope = rememberCoroutineScope()

    val currentRealIndex = resolveInfiniteCarouselIndex(pager.currentPage, films.size)
    val settledRealIndex = resolveInfiniteCarouselIndex(pager.settledPage, films.size)
    val current = films[settledRealIndex]
    var paused by rememberSaveable { mutableStateOf(false) }
    val auto = infiniteLoop && idle && !dragging && !paused && LocalPageActive.current &&
        LocalWindowInfo.current.isWindowFocused && !reduced
    val autoProgress = remember { Animatable(0f) }
    val interval = if (Theme.stylePack == AppStylePack.JOURNAL) 11_000 else 6_500

    LaunchedEffect(pager.settledPage, auto, films.size, current.id, interval) {
        autoProgress.snapTo(0f)
        if (!auto) return@LaunchedEffect
        autoProgress.animateTo(1f, tween(durationMillis = interval, easing = LinearEasing))
        if (!pager.isScrollInProgress) {
            val nextPage = (pager.currentPage + 1).coerceAtMost(virtualCount - 1)
            pager.animateScrollToPage(
                page = nextPage,
                animationSpec = spring(dampingRatio = 0.90f, stiffness = 200f),
            )
        }
    }

    val shade by animateColorAsState(cinemaTint(current.poster.ifBlank { current.backdrop }), tween(if (reduced) 0 else 500), label = "cinema")
    val fontScale = LocalDensity.current.fontScale
    val pack = Theme.stylePack
    val signature = pack.isSignature
    val stub = pack == AppStylePack.ADMISSION
    val edition = pack.isEditionCover
    val radius = pack.spotlightRadius
    val shape = RoundedCornerShape(radius)
    val navigationInk = when {
        stub -> Color(0xFF123334)
        edition -> Theme.Colors.Text
        else -> Color.White
    }
    val height = when {
        signature -> (if (wide) 244.dp else if (pack == AppStylePack.DARKROOM) 248.dp else 268.dp) +
            (90 * (fontScale - 1).coerceIn(0f, 1f)).dp
        wide -> 244.dp
        else -> maxOf(196.dp, (104 + 72 * fontScale).dp)
    }
    val rimBrush = Brush.verticalGradient(
        listOf(
            Color.White.copy(alpha = if (Theme.isDark) 0.28f else 0.44f),
            Color.White.copy(alpha = 0.08f),
            Color.Black.copy(alpha = 0.20f),
        ),
    )

    Box(
        Modifier.fillMaxWidth().height(height)
            .momoLedge(
                id = "home-spotlight",
                kind = MomoLedgeKind.HERO_CARD,
                cornerRadius = radius,
                allowPeekBehind = !dragging && !pager.isScrollInProgress && !stub,
                label = current.title,
                movieId = current.id,
                movieTitle = current.title,
                movieGenres = current.genres,
            )
            .then(when {
            stub -> Modifier.clip(StubShape(radius, 40.dp)).background(Color(0xFFDBEBDF))
            edition -> Modifier.clip(shape).background(Theme.Colors.Surface).border(1.dp, Theme.Colors.Border, shape)
            pack == AppStylePack.DARKROOM -> Modifier.clip(shape).background(Brush.linearGradient(listOf(shade, Color(0xFF0B0E10))))
            else -> Modifier.appleFloatingShadow(shape, elevation = 18.dp).clip(shape)
                .background(Brush.linearGradient(listOf(shade, Color(0xFF0B0E17))))
                .border(Theme.Space.Hairline, rimBrush, shape)
        }),
    ) {
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize(),
            key = { page -> if (infiniteLoop) page else films[page].id },
        ) { page ->
            val realIndex = resolveInfiniteCarouselIndex(page, films.size)
            val film = films[realIndex]
            val full = film.backdrop.isNotBlank() && film.backdrop != film.poster
            val artwork = if (edition) film.poster.ifBlank { film.backdrop } else if (full) film.backdrop else film.poster
            val pageShade = if (realIndex == settledRealIndex) shade else cinemaTint(film.poster.ifBlank { film.backdrop })
            val offsetProvider = { if (reduced) 0f else (pager.currentPage - page) + pager.currentPageOffsetFraction }
            val interaction = remember { MutableInteractionSource() }
            Box(
                Modifier.fillMaxSize()
                    .heroPosterAnchor(
                        state = if (page == pager.currentPage) heroState else null,
                        movieId = film.id,
                        slot = "spotlight",
                        artwork = artwork,
                        cornerRadius = radius,
                        hideWhileFlying = false,
                    )
                    .combinedClickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = "查看影片详情",
                        onLongClickLabel = if (onLongClick != null) "打开快捷菜单" else null,
                        onClick = {
                            haptics.tap()
                            heroState?.selectNextSlot("spotlight")
                            open(film)
                        },
                        onLongClick = onLongClick?.let { handler ->
                            {
                                haptics.hold()
                                handler(film)
                            }
                        },
                    ),
            ) filmCard@{
                if (signature) {
                    val favorite = library?.isFavorite(film.id) == true
                    val eligible = library != null && !film.id.isDeviceMovieId() &&
                        (film.id.startsWith("xbpq:") || library.getPlaybackRoutes(film.id).isNotEmpty())
                    val history = library?.historyFor(film.id)
                    val resume = history?.takeUnless { film.episodeCount <= 1 && isHistoryWatched(it) }
                    SignatureSpotlight(film, pageShade, realIndex + 1, favorite,
                        if (eligible) ({ library?.setFavorite(film, !favorite); Unit }) else null,
                        compact = wide || fontScale > 1.4f, offset = offsetProvider, history = resume, count = films.size,
                        onOpenIssue = onOpenIssue) {
                        heroState?.selectNextSlot("spotlight")
                        if (onPlay == null) open(film) else onPlay(film, resume)
                    }
                    return@filmCard
                }
                CinemaCardArtwork(
                    movie = film,
                    shade = pageShade,
                    pageOffsetProvider = offsetProvider,
                    floatingPosterHeightFraction = if (wide) 0.80f else 0.78f,
                    floatingPosterEndPadding = if (wide) 22.dp else 18.dp,
                    floatingPosterTiltDeg = 3.2f,
                )
                Column(
                    Modifier.fillMaxHeight()
                        .fillMaxWidth(if (full) 0.76f else 0.62f)
                        .padding(start = 20.dp, top = 18.dp, bottom = if (infiniteLoop) 46.dp else 20.dp)
                        .graphicsLayer {
                            val offset = offsetProvider().coerceIn(-1f, 1f)
                            translationX = offset * 24.dp.toPx()
                            alpha = (1f - offset.absoluteValue * 0.55f).coerceIn(0f, 1f)
                        },
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val topMeta = listOf(film.year, film.region, film.genres)
                        .filter(String::isNotBlank).distinct().joinToString(" · ")
                    if (topMeta.isNotBlank()) {
                        AppText(topMeta, style = Theme.Type.Caption, color = Theme.Colors.OnMedia, maxLines = 1)
                    }
                    Spacer(Modifier.weight(1f))
                    AppText(
                        film.title,
                        style = if (fontScale > 1.15f) Theme.Type.Title else Theme.Type.PageTitle,
                        color = Color.White,
                        maxLines = if (fontScale > 1.45f) 1 else 2,
                    )
                    val score = remember(film.score) { homePosterScore(film.score) }
                    val status = remember(film.status) { homePosterStatus(film.status) }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        if (score.isNotEmpty() && fontScale <= 1.4f) {
                            AppText("★ $score", style = Theme.Type.NumericLabel, color = Color(0xFFFFDB8F), maxLines = 1)
                        }
                        if (status.isNotBlank()) {
                            AppText(status, Modifier.weight(1f, fill = false), style = Theme.Type.Caption, color = Theme.Colors.MediaSecondary, maxLines = 1)
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AppText("详情", style = Theme.Type.Label, color = Color.White, maxLines = 1)
                            AppIcon(Theme.IconPaths.Chevron, Modifier.size(14.dp), tint = Color.White)
                        }
                    }
                }
            }
        }
        if (signature && fontScale < 1.6f && !(films.size == 5 && !wide && fontScale > 1.2f)) {
            Row(Modifier.align(Alignment.BottomEnd).padding(end = 13.dp, bottom = 14.dp).petObstacle(),
                verticalAlignment = Alignment.CenterVertically) {
                AppText("详情", style = Theme.Type.Caption, color = navigationInk, maxLines = 1)
                AppIcon(Theme.IconPaths.Chevron, Modifier.size(14.dp), tint = navigationInk)
            }
        }
        // 外置固定底部指示条：滑动过程不随页面飘走，当前项内嵌平滑自动轮播进度填充，支持轻点最短路径跳转。
        if (films.size > 1) {
            Row(
                Modifier.align(Alignment.BottomStart).padding(start = 12.dp, bottom = 6.dp).petObstacle(),
                horizontalArrangement = Arrangement.spacedBy(0.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                films.indices.forEach { dot ->
                    val active = currentRealIndex == dot
                    val dotWidth by animateDpAsState(
                        targetValue = if (active) 26.dp else 6.dp,
                        animationSpec = if (reduced) snap() else spring(Spring.DampingRatioNoBouncy, 460f),
                        label = "cinema-dot-$dot",
                    )
                    Box(
                        Modifier.size(if (signature) 27.dp else 32.dp, 38.dp)
                            .hapticClickable(pressScale = false) {
                                val delta = resolveShortestCarouselDelta(currentRealIndex, dot, films.size)
                                if (delta != 0) {
                                    val target = (pager.currentPage + delta).coerceIn(0, virtualCount - 1)
                                    scope.launch {
                                        if (reduced) pager.scrollToPage(target)
                                        else pager.animateScrollToPage(
                                            page = target,
                                            animationSpec = spring(dampingRatio = 0.88f, stiffness = 320f),
                                        )
                                    }
                                }
                            }
                            .semantics {
                                role = Role.Tab
                                selected = active
                                contentDescription = "第 ${dot + 1} 部，共 ${films.size} 部，${films[dot].title}"
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            Modifier.width(dotWidth).height(5.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(navigationInk.copy(alpha = if (active && !auto) 1f else .36f))
                                .drawBehind {
                                    if (active && auto) {
                                        val frac = autoProgress.value.coerceIn(0.10f, 1f)
                                        drawRoundRect(
                                            color = navigationInk,
                                            size = Size(size.width * frac, size.height),
                                            cornerRadius = CornerRadius(size.height * .5f),
                                        )
                                    }
                                },
                        )
                    }
                }
                if (!reduced) {
                    Box(
                        Modifier.size(38.dp)
                            .hapticClickable { paused = !paused }
                            .semantics {
                                role = Role.Button
                                contentDescription = if (paused) "继续自动轮播" else "暂停自动轮播"
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        AppIcon(
                            if (paused) Theme.IconPaths.Play else Theme.IconPaths.Pause,
                            Modifier.size(17.dp), tint = navigationInk, filled = paused || Theme.isAnimeIcons,
                        )
                    }
                }
            }
        }
    }
}

/**
 * 影院首页紧凑续播横滑条：
 * - 单部剧直接展示带进度条与独立液态玻璃播放钮的精致续播卡；
 * - 同时追多部剧时自动切换为 HorizontalPager Peek（右侧露出下一部边缘），一滑切剧续播无需展开纯文字列表。
 */
@Composable
internal fun CompactResumeStrip(
    recent: List<Pair<Movie, WatchHistory>>,
    resumeLabels: Map<String, String?> = emptyMap(),
    heroState: HeroTransitionState? = null,
    onLongClick: ((Movie) -> Unit)? = null,
    onOpen: (Movie, WatchHistory) -> Unit,
) {
    if (recent.isEmpty()) return
    if (recent.size == 1) {
        val (movie, record) = recent.first()
        CompactResume(
            movie = movie,
            record = record,
            resumeLabel = resumeLabels[movie.id],
            heroState = heroState,
            onLongClick = onLongClick?.let { handler -> { handler(movie) } },
            modifier = Modifier.momoLedge(
                id = "home-resume-strip",
                kind = MomoLedgeKind.CARD,
                cornerRadius = Theme.Radius.Card,
                allowPeekBehind = false,
                label = movie.title,
                movieId = movie.id,
                movieTitle = movie.title,
                movieGenres = movie.genres,
            ),
        ) { onOpen(movie, record) }
        return
    }
    val pager = rememberPagerState(pageCount = { recent.size })
    HorizontalPager(
        state = pager,
        modifier = Modifier.fillMaxWidth().momoLedge(
            id = "home-resume-strip",
            kind = MomoLedgeKind.CARD,
            cornerRadius = Theme.Radius.Card,
            allowPeekBehind = false,
            label = recent.getOrNull(pager.settledPage)?.first?.title.orEmpty(),
            movieId = recent.getOrNull(pager.settledPage)?.first?.id.orEmpty(),
            movieTitle = recent.getOrNull(pager.settledPage)?.first?.title.orEmpty(),
            movieGenres = recent.getOrNull(pager.settledPage)?.first?.genres.orEmpty(),
        ),
        contentPadding = PaddingValues(end = 30.dp),
        pageSpacing = Theme.Space.Small,
        key = { recent[it].first.id },
    ) { idx ->
        val (movie, record) = recent[idx]
        CompactResume(
            movie = movie,
            record = record,
            resumeLabel = resumeLabels[movie.id],
            heroState = if (idx == pager.currentPage) heroState else null,
            pagerBadge = "${idx + 1}/${recent.size}",
            onLongClick = onLongClick?.let { handler -> { handler(movie) } },
            modifier = Modifier.graphicsLayer {
                val offset = ((pager.currentPage - idx) + pager.currentPageOffsetFraction).absoluteValue.coerceIn(0f, 1f)
                val s = 1f - offset * 0.04f
                scaleX = s
                scaleY = s
                alpha = 1f - offset * 0.22f
            },
        ) { onOpen(movie, record) }
    }
}

/** 单条紧凑续播玻璃卡：显式接入 `CatalogGlassStyle.SCROLL` + 续播调参域，内置进度线、剩余时长与独立果冻播放圆钮。 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CompactResume(
    movie: Movie,
    record: WatchHistory,
    resumeLabel: String? = null,
    heroState: HeroTransitionState? = null,
    pagerBadge: String? = null,
    onLongClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    open: () -> Unit,
) {
    val shape = RoundedCornerShape(Theme.Radius.Card)
    val thumbShape = RoundedCornerShape(Theme.Radius.Poster)
    val artwork = movie.backdrop.ifBlank { movie.poster }
    val tint = cinemaTint(movie.poster.ifBlank { artwork })
    val playShape = RoundedCornerShape(Theme.Radius.Pill)
    val display = resolveHistoryDisplayState(record, movie.episodeCount)
    val subtitle = resumeLabel ?: resolveResumeSubtitle(
        movie, record, compact = LocalWindowLayout.current.contentWidthDp < 390 || LocalDensity.current.fontScale > 1.15f,
    )
    val haptics = LocalInteractionHaptics.current
    val interaction = remember { MutableInteractionSource() }
    val launchPlayback = {
        heroState?.selectNextSlot("compact-resume")
        open()
    }
    AmbientGlassSurface(
        shape = shape,
        style = CatalogGlassStyle.SCROLL,
        pressDeformation = true,
        pressTier = JellyPressTier.LIGHT,
        modifier = modifier
            .fillMaxWidth()
            .combinedClickable(
                interactionSource = interaction,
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
            ),
    ) {
        Box(Modifier.fillMaxWidth().clip(shape)) {
        val paper = Theme.Colors.Surface
        Box(Modifier.matchParentSize().background(lerp(paper, tint, .13f))) {
            AssetImage(artwork, "", Modifier.fillMaxSize().graphicsLayer { alpha = .24f }.clearAndSetSemantics { })
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(
                paper.copy(alpha = .98f), paper.copy(alpha = .9f), paper.copy(alpha = .28f)))))
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier.size(44.dp, 58.dp)
                    .heroPosterAnchor(heroState, movie.id, slot = "compact-resume", artwork = movie.poster.ifBlank { movie.backdrop }, cornerRadius = Theme.Radius.Poster)
                    .clip(thumbShape)
                    .background(Theme.Colors.PosterFallback)
                    .border(Theme.Space.Hairline, Color.White.copy(alpha = 0.24f), thumbShape),
            ) {
                AssetImage(
                    movie.poster.ifBlank { movie.backdrop }, movie.title, Modifier.fillMaxSize().clearAndSetSemantics { },
                    alignment = HeroPosterAlignment, placeholder = { CinemaStandIn(movie.id) },
                )
            }
            Column(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                ) {
                    WallpaperText(
                        movie.title,
                        style = Theme.Type.Label,
                        color = Theme.Colors.Text,
                        maxLines = 1,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    pagerBadge?.let { ResumePageDots(it, Theme.Colors.Accent) }
                }
                WallpaperText(
                    subtitle,
                    style = Theme.Type.NumericCaption,
                    color = Theme.Colors.Secondary,
                    maxLines = 2,
                )
                ThinProgressFraction(display.visualProgress)
            }
            Box(
                Modifier.size(Theme.Size.Touch).petObstacle()
                    .clip(playShape)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Theme.Colors.AccentSurface.copy(alpha = if (Theme.isDark) 0.74f else 0.88f),
                                Theme.Colors.Accent.copy(alpha = if (Theme.isDark) 0.22f else 0.16f),
                            ),
                        ),
                    )
                    .border(Theme.Space.Hairline, Theme.Colors.Accent.copy(alpha = 0.40f), playShape)
                    .dampedJellyClickable(tier = JellyPressTier.LIGHT, cancelOnDrag = true, shape = playShape) {
                        launchPlayback()
                    }
                    .semantics {
                        role = Role.Button
                        contentDescription = "继续播放 ${movie.title}"
                    },
                contentAlignment = Alignment.Center,
            ) {
                AppIcon(Theme.IconPaths.Play, Modifier.size(18.dp).offset(x = 1.dp), tint = Theme.Colors.Accent, filled = true)
            }
        }
        }
    }
}

@Composable
internal fun ResumePageDots(badge: String, ink: Color) {
    val current = badge.substringBefore('/').toIntOrNull() ?: return
    val count = badge.substringAfter('/').toIntOrNull()?.takeIf { it in 2..5 } ?: return
    Row(Modifier.clearAndSetSemantics { contentDescription = "最近观看，第 $current 部，共 $count 部" },
        horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { index ->
            val active = index + 1 == current
            Box(Modifier.size(if (active) 10.dp else 4.dp, 4.dp).clip(RoundedCornerShape(4.dp))
                .background(ink.copy(alpha = if (active) 1f else .33f)))
        }
    }
}
