package com.moying.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
internal fun cinemaTint(source: String): Color {
    val context = LocalContext.current.applicationContext
    val tint by produceState(PosterColorExtractor.peek(source), source) {
        value = PosterColorExtractor.extract(context, source)
    }
    return lerp(tint ?: Theme.Colors.Accent, Color(0xFF071020), .56f)
}

@Composable
internal fun CinemaSpotlight(
    films: List<Movie>,
    idle: Boolean,
    wide: Boolean,
    heroState: HeroTransitionState? = null,
    open: (Movie) -> Unit,
) {
    if (films.isEmpty()) return
    val pager = rememberPagerState { films.size }
    val dragging by pager.interactionSource.collectIsDraggedAsState()
    val reduced = LocalReducedMotion.current
    val current = films[pager.settledPage.coerceIn(films.indices)]
    val auto = films.size > 1 && idle && !dragging && LocalPageActive.current &&
        LocalWindowInfo.current.isWindowFocused && !reduced
    LaunchedEffect(current.id, auto, films.size) {
        if (auto) {
            delay(6500)
            if (!pager.isScrollInProgress) {
                val next = (pager.currentPage + 1) % films.size
                pager.animateScrollToPage(next)
            }
        }
    }
    val shade by animateColorAsState(cinemaTint(current.poster), tween(if (reduced) 0 else 500), label = "cinema")
    val shape = RoundedCornerShape(28.dp)
    Box(Modifier.fillMaxWidth().height(if (wide) 244.dp else 202.dp).clip(shape)
        .background(Brush.linearGradient(listOf(shade, Color(0xff0B0E17))))
        .border(1.dp, Color.White.copy(alpha = .14f), shape)) {
        HorizontalPager(pager, Modifier.fillMaxSize(), key = { films[it].id }) { i ->
            val film = films[i]
            val full = film.backdrop.isNotBlank() && film.backdrop != film.poster
            val artwork = if (full) film.backdrop else film.poster
            Box(
                Modifier.fillMaxSize()
                    .heroPosterAnchor(heroState, film.id, slot = "spotlight", artwork = artwork, cornerRadius = 28.dp)
                    .hapticClickable {
                        heroState?.selectNextSlot("spotlight")
                        open(film)
                    },
            ) {
                // 目录只给竖版封面时完整保留人物，不把竖图拉成横幅。
                if (full) AssetImage(film.backdrop, film.title, Modifier.matchParentSize())
                else AssetImage(film.poster, film.title, Modifier.align(Alignment.CenterEnd)
                    .fillMaxHeight().fillMaxWidth(if (wide) .48f else .45f))
                Box(Modifier.matchParentSize().background(Brush.horizontalGradient(
                    0f to shade, .43f to shade.copy(alpha = .96f), .74f to Color.Transparent)))
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                    .45f to Color.Transparent, 1f to Color(0xB300030B))))
                Column(Modifier.fillMaxHeight().fillMaxWidth(.63f).padding(start = 19.dp, top = 17.dp, bottom = 30.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    val topMeta = listOf(film.year, film.region, film.genres).filter(String::isNotBlank).joinToString("  ·  ")
                    if (topMeta.isNotBlank()) {
                        AppText(topMeta, style = Theme.Type.Caption, color = Color.White.copy(alpha = .84f), maxLines = 1)
                    }
                    Spacer(Modifier.weight(1f))
                    AppText(film.title, style = Theme.Type.PageTitle, color = Color.White, maxLines = 2)
                    val scoreText = PosterBadgePolicy.displayPosterScore(film.score).takeIf { it.isNotBlank() }?.let { "★ $it" }
                    val statusText = PosterBadgePolicy.displayPosterStatus(film.status).takeIf { it.isNotBlank() }
                    val bottomMeta = listOfNotNull(scoreText, statusText).joinToString("    ")
                    if (bottomMeta.isNotBlank()) {
                        AppText(bottomMeta, style = Theme.Type.Caption, color = Color.White, maxLines = 1)
                    }
                }
            }
        }
        if (films.size > 1) {
            val activeIndex = pager.currentPage.coerceIn(films.indices)
            Row(
                Modifier.align(Alignment.BottomStart).padding(start = 19.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                films.indices.forEach { dot ->
                    val dotWidth by animateDpAsState(
                        targetValue = if (activeIndex == dot) 20.dp else 5.dp,
                        animationSpec = if (reduced) snap() else spring(Spring.DampingRatioNoBouncy, 480f),
                        label = "cinema-dot-$dot",
                    )
                    Box(Modifier.width(dotWidth).height(4.dp)
                        .clip(RoundedCornerShape(4.dp)).background(Color.White.copy(alpha = if (activeIndex == dot) .96f else .36f)))
                }
            }
        }
    }
}

@Composable
internal fun CompactResume(
    movie: Movie,
    record: WatchHistory,
    heroState: HeroTransitionState? = null,
    open: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val thumbShape = RoundedCornerShape(10.dp)
    AmbientGlassSurface(
        shape = shape,
        style = CatalogGlassStyle.SCROLL,
        modifier = Modifier.fillMaxWidth().hapticClickable {
            heroState?.selectNextSlot("compact-resume")
            open()
        },
    ) {
        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(
                Modifier.size(40.dp, 52.dp)
                    .heroPosterAnchor(heroState, movie.id, slot = "compact-resume", artwork = movie.poster, cornerRadius = 10.dp)
                    .graphicsLayer { alpha = if (heroState?.isHidingAnchor(movie.id, "compact-resume") == true) 0f else 1f }
                    .clip(thumbShape),
            ) {
                AssetImage(movie.poster, movie.title, Modifier.fillMaxSize())
            }
            Column(Modifier.weight(1f)) {
                WallpaperText(movie.title, style = Theme.Type.Label, color = Theme.Colors.Text, maxLines = 1)
                WallpaperText("继续观看 · ${episodeLabel(movie, record.episode)} · ${formatTime(record.positionMillis)}",
                    style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 1)
            }
            AppIcon(Theme.IconPaths.Play, Modifier.size(22.dp), tint = Theme.Colors.Accent, filled = true)
            Spacer(Modifier.width(2.dp))
        }
    }
}
