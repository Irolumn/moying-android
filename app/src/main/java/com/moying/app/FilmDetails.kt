package com.moying.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun relatedFilms(film: Movie, candidates: List<Movie>, feedback: RecommendationFeedbackSnapshot = RecommendationFeedbackSnapshot()): List<Movie> {
    val genres = metadataValues(film.genres).toSet()
    return candidates.asSequence()
        .filterNot { feedback.isDismissed(it) }
        .filter { it.id != film.id && it.recommendationTitleKey() != film.recommendationTitleKey() }
        .distinctBy { it.recommendationTitleKey() }
        .map { other ->
            val common = metadataValues(other.genres).count { it in genres }
            other to (common * 2 + if (film.category.isNotBlank() && other.category == film.category) 1 else 0)
        }
        .filter { it.second > 0 }.sortedByDescending { it.second }.take(10).map { it.first }.toList()
}

@Composable
internal fun FilmDetails(
    first: Movie, repository: TvBoxMovieRepository, state: HomeState,
    hero: HeroTransitionState, dismiss: () -> Unit, play: (Movie) -> Unit,
    onManageCollections: ((Movie) -> Unit)? = null,
    onNotInterested: ((Movie) -> Unit)? = null,
    feedback: RecommendationFeedbackSnapshot = RecommendationFeedbackSnapshot(),
) {
    val stack = remember(first.id) { mutableStateListOf(first) }
    val current = stack.last()
    val goBack = { if (stack.size > 1) { stack.removeAt(stack.lastIndex); Unit } else dismiss() }
    BackHandler(onBack = goBack)
    key(current.id) {
        var movie by remember { mutableStateOf(repository.getMovie(current.id) ?: current) }
        var ready by remember { mutableStateOf(repository.getPlaybackRoutes(current.id).isNotEmpty()) }
        var retry by remember { mutableIntStateOf(0) }
        var failed by remember { mutableStateOf(false) }
        LaunchedEffect(retry) {
            if (!ready) {
                failed = false
                try {
                    ready = withContext(Dispatchers.IO) { repository.ensureMovieDetailLoaded(current.id).isNotEmpty() }
                    movie = repository.getMovie(current.id) ?: current
                    failed = !ready
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { failed = true }
            }
        }
        val candidates = state.movies.toList()
        val favorites = repository.favorites
        val suggestions = remember(movie, candidates, favorites, feedback) {
            relatedFilms(movie, candidates.take(100) + favorites.take(32), feedback)
        }
        val record = repository.history.firstOrNull { it.movieId == movie.id }
        val reduced = LocalReducedMotion.current
        val entrance = remember { Animatable(if (reduced) 1f else 0f) }
        LaunchedEffect(Unit) { entrance.animateTo(1f, AppleMotion.floatSmooth(reduced)) }
        val tint = cinemaTint(movie.poster)
        val base = Theme.Colors.Background
        val shape = RoundedCornerShape(18.dp)
        Box(Modifier.fillMaxSize().background(base).pointerInput(Unit) {
            awaitPointerEventScope { while (true) awaitPointerEvent() }
        }) {
            Column(Modifier.fillMaxSize().graphicsLayer {
                alpha = entrance.value
                translationY = 16.dp.toPx() * (1f - entrance.value)
            }.verticalScroll(rememberScrollState()).navigationBarsPadding()) {
                Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(tint, base)))) {
                    val artwork = movie.backdrop.ifBlank { movie.poster }
                    if (artwork.isNotBlank()) {
                        AssetImage(artwork, movie.title, Modifier.matchParentSize().graphicsLayer { alpha = .46f })
                        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                            0f to tint.copy(alpha = .55f), .45f to tint.copy(alpha = .22f), 1f to base)))
                    }
                    Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Spacer(Modifier.height(56.dp))
                        if (movie.poster.isNotBlank()) {
                            AssetImage(movie.poster, movie.title, Modifier.width(158.dp).aspectRatio(2f/3)
                                .appleFloatingShadow(shape, elevation = 14.dp).clip(shape)
                                .heroPosterAnchor(hero, movie.id, slot = "details", artwork = movie.poster, cornerRadius = 18.dp))
                        }
                        Spacer(Modifier.height(22.dp))
                        AppText(movie.title, style = Theme.Type.PageTitle, color = Theme.Colors.Text, maxLines = 3)
                    }
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(15.dp)) {
                    val detailMeta = listOf(
                        PosterBadgePolicy.displayPosterScore(movie.score).takeIf { it.isNotBlank() }?.let { "★ $it" }.orEmpty(),
                        movie.year,
                        movie.region,
                        movie.genres,
                        PosterBadgePolicy.displayPosterStatus(movie.status),
                    ).filter { it.isNotBlank() }.joinToString("  ·  ")
                    if (detailMeta.isNotBlank()) {
                        AppText(detailMeta, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 2)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        val label = when {
                            failed -> "重新获取线路"
                            !ready -> "正在载入影片…"
                            record != null -> "继续播放  ·  ${episodeLabel(movie, record.episode)}  ${formatTime(record.positionMillis)}"
                            else -> "立即播放"
                        }
                        ActionButton(label, {
                            if (failed) retry++
                            else {
                                hero.selectNextSlot("details")
                                play(movie)
                            }
                        }, Modifier.weight(1f), enabled = ready || failed)
                        if (ready) FavoriteButton(repository.isFavorite(movie.id),
                            { repository.setFavorite(movie, !repository.isFavorite(movie.id)) }, title = movie.title)
                    }
                    if (ready && (onManageCollections != null || onNotInterested != null)) {
                        Row(horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                            onManageCollections?.let { manage ->
                                PlayerChip("片库分组", { manage(movie) }, glass = true)
                            }
                            onNotInterested?.let { dislike ->
                                PlayerChip("不感兴趣", {
                                    dislike(movie)
                                    dismiss()
                                }, glass = true)
                            }
                        }
                    }
                    if (movie.director.isNotBlank()) AppText("导演  ${movie.director}", style = Theme.Type.Label, maxLines = 2)
                    if (movie.cast.isNotBlank()) AppText("主演  ${movie.cast}", style = Theme.Type.Label, maxLines = 4)
                    if (movie.synopsis.isNotBlank()) {
                        AppText("剧情简介", style = Theme.Type.Section)
                        PlayerSynopsis(movie.id, movie.synopsis)
                    }
                    if (suggestions.isNotEmpty()) {
                        AppText("相关推荐", style = Theme.Type.Section)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            items(suggestions, key = { it.id }) { other ->
                                Column(Modifier.width(103.dp).hapticClickable {
                                    if (stack.size >= 12) stack.removeAt(1)
                                    stack.add(other)
                                }) {
                                    AssetImage(other.poster, other.title, Modifier.fillMaxWidth().aspectRatio(2f/3).clip(shape))
                                    AppText(other.title, Modifier.padding(top = 6.dp), style = Theme.Type.Caption, maxLines = 2)
                                }
                            }
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                }
            }
            AmbientGlassSurface(
                Modifier.statusBarsPadding().padding(12.dp),
                shape = RoundedCornerShape(Theme.Radius.Pill),
                tint = Color(0x66070B10),
                style = CatalogGlassStyle.SCROLL,
                pressDeformation = true,
                pressTier = JellyPressTier.LIGHT,
            ) {
                IconAction("返回", Theme.IconPaths.Back, goBack, tint = Color.White, jelly = false)
            }
        }
    }
}
