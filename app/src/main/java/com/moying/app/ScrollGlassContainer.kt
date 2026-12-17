package com.moying.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/** Only unconsumed edge drag moves the glass. Ordinary scrolling adds no animation work. */
@Stable
internal class ScrollGlassMotion(
    private val scope: CoroutineScope,
    private val maxPull: Float,
) {
    var edgePull by mutableFloatStateOf(0f)
        private set
    private var returnJob: Job? = null

    val connection = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (source == NestedScrollSource.UserInput && abs(available.y) > Theme.ScrollGlass.MinimumPull) {
                returnJob?.cancel()
                returnJob = null
                val resistance = (1f - abs(edgePull) / maxPull).coerceIn(0f, 1f)
                edgePull = (edgePull + available.y * Theme.ScrollGlass.EdgePullGain * resistance)
                    .coerceIn(-maxPull, maxPull)
            } else if (abs(consumed.y) > Theme.ScrollGlass.MinimumPull) {
                release()
            }
            return Offset.Zero
        }

        override suspend fun onPreFling(available: Velocity): Velocity {
            release()
            return Velocity.Zero
        }

        override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
            release()
            return Velocity.Zero
        }
    }

    private fun release() {
        if (returnJob?.isActive == true) return
        if (abs(edgePull) <= Theme.ScrollGlass.MinimumPull) {
            edgePull = 0f
            return
        }
        returnJob = scope.launch {
            Animatable(edgePull).animateTo(
                targetValue = 0f,
                animationSpec = spring(
                    dampingRatio = Theme.ScrollGlass.EdgeReturnDamping,
                    stiffness = Theme.ScrollGlass.EdgeReturnStiffness,
                ),
            ) { edgePull = value }
            edgePull = 0f
        }
    }

    fun dispose() {
        returnJob?.cancel()
        returnJob = null
    }
}

@Composable
internal fun rememberScrollGlassMotion(): ScrollGlassMotion {
    val scope = rememberCoroutineScope()
    val maxPull = with(LocalDensity.current) { Theme.ScrollGlass.MaxEdgePull.toPx() }
    val motion = remember(scope, maxPull) { ScrollGlassMotion(scope, maxPull) }
    DisposableEffect(motion) { onDispose { motion.dispose() } }
    return motion
}

@Composable
internal fun ScrollGlassContainer(
    modifier: Modifier = Modifier,
    motion: ScrollGlassMotion? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val cardShape = RoundedCornerShape(Theme.ScrollGlass.Radius)
    val cardWash = if (Theme.isDark) Color(0xFF101520).copy(alpha = 0.20f) else Color(0xFFFFFFFF).copy(alpha = 0.28f)
    AmbientGlassSurface(
        modifier = modifier
            .graphicsLayer { translationY = motion?.edgePull ?: 0f },
        shape = cardShape,
        style = CatalogGlassStyle.SCROLL,
        surfaceOverlay = { outline -> drawOutline(outline, cardWash) },
        content = content,
    )
}

internal fun isHistoryWatched(record: WatchHistory): Boolean =
    EpisodeProgress(record.positionMillis, record.durationMillis).watched

/** 共享播放进度卡片：首页续播使用舒适高度，历史列表使用紧凑高度并支持左滑快速删除与已看完/剩余时长提示。 */
@Composable
internal fun PlaybackHistoryGlassContainer(
    movie: Movie,
    record: WatchHistory,
    modifier: Modifier = Modifier,
    motion: ScrollGlassMotion? = null,
    loadingDeferred: Boolean = false,
    label: String? = null,
    compact: Boolean = false,
    editing: Boolean = false,
    heroState: HeroTransitionState? = null,
    allowSwipeToDelete: Boolean = true,
    onOpen: () -> Unit,
    onDelete: (() -> Unit)? = null,
) {
    val display = resolveHistoryDisplayState(record, movie.episodeCount)
    val watched = display.episodeFinished
    val remainingMillis = (record.durationMillis - record.positionMillis).coerceAtLeast(0L)
    val progressText = when {
        display.seriesFinished -> "${episodeLabel(movie, record.episode)} · 已看完"
        watched -> "${episodeLabel(movie, record.episode)} · 本集已看完"
        record.durationMillis > record.positionMillis && remainingMillis > 0L ->
            "${episodeLabel(movie, record.episode)} · 已看 ${formatTime(record.positionMillis)} · 剩 ${formatTime(remainingMillis)}"
        else -> "${episodeLabel(movie, record.episode)} · 已看 ${formatTime(record.positionMillis)}"
    }
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val feedback = LocalInteractionHaptics.current
    val revealWidthPx = with(density) { 84.dp.toPx() }
    val swipeDeletePx = with(density) { 148.dp.toPx() }
    val swipeOffset = remember(movie.id) { Animatable(0f) }
    val latestDelete by rememberUpdatedState(onDelete)
    val allowSwipe = allowSwipeToDelete && onDelete != null && !editing

    val cardRadius = if (compact) Theme.Radius.Card else Theme.ScrollGlass.Radius
    val minHeight = if (compact) Theme.ScrollGlass.CompactHistoryHeight else Theme.ScrollGlass.MinHeight
    val posterWidth = if (compact) Theme.ScrollGlass.CompactPosterWidth else Theme.ScrollGlass.PosterWidth
    val contentPadding = if (compact) Theme.Space.Medium else Theme.ScrollGlass.ContentPadding

    val cardShape = RoundedCornerShape(cardRadius)
    val isDarkCard = Theme.isDark
    val lowPowerCard = LocalGlassPerformanceMode.current
    Box(
        modifier.fillMaxWidth()
            .liquidGlassShadow({ cardShape }) { defaultLiquidGlassShadow(CatalogGlassStyle.SCROLL, isDarkCard, lowPowerCard) }
            .clip(cardShape),
    ) {
        if (allowSwipe && swipeOffset.value < -4f) {
            Box(
                Modifier.matchParentSize()
                    .background(Theme.Colors.BatteryLow.copy(alpha = .85f))
                    .padding(end = Theme.Space.Large),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Box(
                    Modifier.heightIn(min = Theme.Size.Touch)
                        .hapticClickable {
                            scope.launch { swipeOffset.snapTo(0f) }
                            latestDelete?.invoke()
                        }
                        .padding(horizontal = Theme.Space.Small),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText("删除", style = Theme.Type.Label, color = Theme.Colors.OnMedia)
                }
            }
        }
        val dragModifier = if (allowSwipe) {
            Modifier.pointerInput(movie.id, allowSwipe) {
                detectHorizontalDragGestures(
                    onHorizontalDrag = { change, dragAmount ->
                        val next = (swipeOffset.value + dragAmount).coerceIn(-swipeDeletePx * 1.15f, 0f)
                        if (next != swipeOffset.value) {
                            change.consume()
                            scope.launch { swipeOffset.snapTo(next) }
                        }
                    },
                    onDragEnd = {
                        val current = swipeOffset.value
                        scope.launch {
                            when {
                                current <= -swipeDeletePx -> {
                                    feedback.confirm()
                                    swipeOffset.snapTo(0f)
                                    latestDelete?.invoke()
                                }
                                current <= -revealWidthPx * .5f -> {
                                    feedback.detent()
                                    swipeOffset.animateTo(-revealWidthPx, spring(dampingRatio = .82f, stiffness = 420f))
                                }
                                else -> swipeOffset.animateTo(0f, spring(dampingRatio = .82f, stiffness = 420f))
                            }
                        }
                    },
                    onDragCancel = {
                        scope.launch { swipeOffset.animateTo(0f, spring(dampingRatio = .82f, stiffness = 420f)) }
                    },
                )
            }
        } else Modifier

        val cardWash = if (isDarkCard) Color(0xFF101520).copy(alpha = 0.22f) else Color(0xFFFFFFFF).copy(alpha = 0.30f)
        AmbientGlassSurface(
            modifier = Modifier.fillMaxWidth()
                .graphicsLayer {
                    translationY = motion?.edgePull ?: 0f
                    translationX = swipeOffset.value
                }
                .then(dragModifier),
            shape = cardShape,
            style = CatalogGlassStyle.SCROLL,
            disableDefaultShadow = true,
            surfaceOverlay = { outline -> drawOutline(outline, cardWash) },
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .heightIn(min = minHeight)
                    .hapticClickable(enabled = !editing) {
                        if (swipeOffset.value < -8f) {
                            scope.launch { swipeOffset.animateTo(0f, spring(dampingRatio = .82f, stiffness = 420f)) }
                        } else onOpen()
                    }
                    .padding(contentPadding),
                horizontalArrangement = Arrangement.spacedBy(if (compact) Theme.Space.Medium else Theme.Space.Large),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AssetImage(
                    movie.poster,
                    movie.title,
                    Modifier.width(posterWidth)
                        .aspectRatio(Theme.Size.CoverAspect)
                        .heroPosterAnchor(heroState, movie.id)
                        .clip(RoundedCornerShape(Theme.Radius.Poster)),
                    loadingDeferred = loadingDeferred,
                )
                Column(
                    Modifier.weight(Theme.Size.Weight),
                    verticalArrangement = Arrangement.spacedBy(if (compact) Theme.Space.XSmall else Theme.Space.Small),
                ) {
                    if (label != null) WallpaperText(label, style = Theme.Type.Micro, color = Theme.Colors.Muted)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        WallpaperText(
                            movie.title,
                            style = if (compact) Theme.Type.Label else Theme.Type.Body,
                            maxLines = 2,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        display.badgeText?.let { badge ->
                            Box(
                                Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                                    .background(Theme.Colors.AccentSurface)
                                    .padding(horizontal = Theme.Space.Small, vertical = Theme.Space.Tiny),
                            ) {
                                AppText(badge, style = Theme.Type.Micro, color = Theme.Colors.Accent)
                            }
                        }
                    }
                    WallpaperText(
                        progressText,
                        style = if (compact) Theme.Type.Micro else Theme.Type.Caption,
                        color = Theme.Colors.Secondary,
                        maxLines = Playback.FirstEpisode,
                    )
                    if (record.durationMillis > 0L || display.episodeFinished) {
                        ThinProgressFraction(display.visualProgress)
                    }
                    val meta = listOf(movie.year, movie.genres).filter { it.isNotBlank() }.joinToString(" · ")
                    if (meta.isNotBlank()) {
                        WallpaperText(
                            meta,
                            style = Theme.Type.Micro,
                            color = Theme.Colors.Muted,
                            maxLines = Playback.FirstEpisode,
                        )
                    }
                }
                if (editing && onDelete != null) {
                    IconAction("删除${movie.title}记录", Theme.IconPaths.Trash, onDelete, tint = Theme.Colors.Danger)
                } else if (!editing) {
                    Box(
                        Modifier.size(38.dp)
                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                            .background(Theme.Colors.AccentSurface.copy(alpha = if (isDarkCard) 0.72f else 0.86f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        IconAction("继续观看${movie.title}", Theme.IconPaths.Play, onOpen, tint = Theme.Colors.Accent)
                    }
                }
            }
        }
    }
}
