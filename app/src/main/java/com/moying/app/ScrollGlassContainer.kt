package com.moying.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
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
    AmbientGlassSurface(
        modifier = modifier
            .graphicsLayer { translationY = motion?.edgePull ?: 0f },
        shape = cardShape,
        style = CatalogGlassStyle.SCROLL,
        content = content,
    )
}

internal fun isHistoryWatched(record: WatchHistory): Boolean =
    EpisodeProgress(record.positionMillis, record.durationMillis).watched

/** 历史卡片左滑删除斜率锁：仅在明确向左拖动且水平位移显著超过纵向位移（>= 1.4×）时接管，避免与内部 Pager 右滑及列表纵滑冲突。 */
internal fun isLeftSwipeDeleteIntent(dx: Float, dy: Float, touchSlop: Float): Boolean =
    dx < -touchSlop && abs(dx) >= abs(dy) * 1.4f

/** 共享播放进度卡片：首页续播使用舒适高度，历史列表使用 88dp 紧凑哑光磨砂卡，支持斜率锁左滑快删与多选批量管理。 */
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
    selected: Boolean = false,
    heroState: HeroTransitionState? = null,
    allowSwipeToDelete: Boolean = true,
    onOpen: () -> Unit,
    onToggleSelect: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
) {
    val display = resolveHistoryDisplayState(record, movie.episodeCount)
    val watched = display.episodeFinished
    val remainingMillis = (record.durationMillis - record.positionMillis).coerceAtLeast(0L)
    val progressText = when {
        display.seriesFinished && movie.episodeCount > Playback.FirstEpisode ->
            "全剧已看完 · 共${movie.episodeCount}集"
        display.seriesFinished -> "${episodeLabel(movie, record.displayEpisode)} · 已看完"
        watched && movie.episodeCount > record.displayEpisode ->
            "${episodeLabel(movie, record.displayEpisode)}已看完 · 续播第${record.displayEpisode + 1}集"
        watched -> "${episodeLabel(movie, record.displayEpisode)} · 本集已看完"
        record.durationMillis > record.positionMillis && remainingMillis > 0L ->
            "${episodeLabel(movie, record.displayEpisode)} · 已看 ${formatTime(record.positionMillis)} · 剩 ${formatTime(remainingMillis)}"
        else -> "${episodeLabel(movie, record.displayEpisode)} · 已看 ${formatTime(record.positionMillis)}"
    }
    val density = LocalDensity.current
    val viewConfig = LocalViewConfiguration.current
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

    val ticket = Theme.stylePack == AppStylePack.ADMISSION
    val journal = Theme.stylePack == AppStylePack.JOURNAL
    val radio = Theme.stylePack == AppStylePack.RADIO
    val theatre = Theme.stylePack == AppStylePack.THEATRE
    val cardShape = if (ticket) StubShape(cardRadius) else RoundedCornerShape(cardRadius)
    val isDarkCard = Theme.isDark
    val lowPowerCard = LocalGlassPerformanceMode.current
    val matteWashColor = when {
        selected -> Theme.Colors.Accent.copy(alpha = if (isDarkCard) 0.16f else 0.12f)
        Theme.stylePack.isSignature -> Theme.Colors.Surface
        compact && isDarkCard -> Color(0xFF141A26).copy(alpha = 0.56f)
        compact -> Color.White.copy(alpha = 0.66f)
        else -> Color.Transparent
    }
    Box(
        modifier.fillMaxWidth()
            .liquidGlassShadow({ cardShape }) { defaultLiquidGlassShadow(CatalogGlassStyle.SCROLL, isDarkCard, lowPowerCard) }
            .clip(cardShape)
            .then(
                if (selected) Modifier.border(1.2.dp, Theme.Colors.Accent.copy(alpha = 0.72f), cardShape)
                else Modifier,
            ),
    ) {
        if (allowSwipe && swipeOffset.value < -4f) {
            Box(
                Modifier.matchParentSize()
                    .background(Theme.Colors.Danger.copy(alpha = .88f))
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
            Modifier.pointerInput(movie.id, allowSwipe, viewConfig.touchSlop) {
                val slop = viewConfig.touchSlop
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val pointerId = down.id
                    var totalDx = 0f
                    var totalDy = 0f
                    var lockedHorizontal = false
                    var abandoned = false
                    val startedRevealed = swipeOffset.value < -4f

                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        if (!change.pressed) break
                        val delta = change.positionChange()
                        if (!lockedHorizontal) {
                            totalDx += delta.x
                            totalDy += delta.y
                            if (!startedRevealed) {
                                // 明确纵向滚动或向右滑动（交还给外部 HorizontalPager）立即放手，零冲突。
                                if (abs(totalDy) > slop && abs(totalDy) > abs(totalDx)) {
                                    abandoned = true
                                    break
                                }
                                if (totalDx > slop && abs(totalDx) >= abs(totalDy)) {
                                    abandoned = true
                                    break
                                }
                                if (isLeftSwipeDeleteIntent(totalDx, totalDy, slop)) {
                                    lockedHorizontal = true
                                    change.consume()
                                    val next = (swipeOffset.value + totalDx).coerceIn(-swipeDeletePx * 1.15f, 0f)
                                    scope.launch { swipeOffset.snapTo(next) }
                                }
                            } else {
                                // 已滑出删除键时允许左右微调关闭或继续左滑删除。
                                if (abs(totalDy) > slop && abs(totalDy) > abs(totalDx) * 1.2f) {
                                    abandoned = true
                                    break
                                }
                                if (abs(totalDx) > slop && abs(totalDx) >= abs(totalDy)) {
                                    lockedHorizontal = true
                                    change.consume()
                                    val next = (swipeOffset.value + totalDx).coerceIn(-swipeDeletePx * 1.15f, 0f)
                                    scope.launch { swipeOffset.snapTo(next) }
                                }
                            }
                        } else {
                            if (delta.x != 0f) {
                                val next = (swipeOffset.value + delta.x).coerceIn(-swipeDeletePx * 1.15f, 0f)
                                change.consume()
                                scope.launch { swipeOffset.snapTo(next) }
                            }
                        }
                    }

                    if (lockedHorizontal && !abandoned) {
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
                    }
                }
            }
        } else Modifier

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
            surfaceOverlay = if (matteWashColor.alpha > 0f) {
                { outline -> drawOutline(outline, matteWashColor) }
            } else null,
        ) {
            Row(
                Modifier.fillMaxWidth()
                    .heightIn(min = minHeight)
                    .hapticClickable {
                        if (editing) {
                            onToggleSelect?.invoke()
                        } else if (swipeOffset.value < -8f) {
                            scope.launch { swipeOffset.animateTo(0f, spring(dampingRatio = .82f, stiffness = 420f)) }
                        } else {
                            heroState?.selectNextSlot("history")
                            onOpen()
                        }
                    }
                    .padding(horizontal = contentPadding, vertical = if (compact) Theme.Space.Small else contentPadding),
                horizontalArrangement = Arrangement.spacedBy(if (compact) Theme.Space.Medium else Theme.Space.Large),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (editing && onToggleSelect != null) {
                    val checkShape = RoundedCornerShape(Theme.Radius.Pill)
                    Box(
                        Modifier.size(24.dp)
                            .clip(checkShape)
                            .background(if (selected) Theme.Colors.Accent else Color.Transparent)
                            .border(
                                width = 1.5.dp,
                                color = if (selected) Theme.Colors.Accent else Theme.Colors.Muted.copy(alpha = 0.72f),
                                shape = checkShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (selected) {
                            AppIcon(Theme.IconPaths.Check, Modifier.size(14.dp), tint = Theme.Colors.OnAccent)
                        }
                    }
                }
                AssetImage(
                    movie.poster,
                    movie.title,
                    Modifier.width(posterWidth)
                        .aspectRatio(Theme.Size.CoverAspect)
                        .heroPosterAnchor(heroState, movie.id, slot = "history", artwork = movie.poster, cornerRadius = Theme.Radius.Poster)
                        .clip(RoundedCornerShape(Theme.Radius.Poster))
                        .libraryPosterTrim(),
                    contentScale = ContentScale.Crop,
                    alignment = HeroPosterAlignment,
                    loadingDeferred = loadingDeferred,
                )
                Column(
                    Modifier.weight(Theme.Size.Weight),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 3.dp else Theme.Space.Small),
                ) {
                    if (label != null) WallpaperText(label, style = Theme.Type.Micro, color = Theme.Colors.Muted)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        WallpaperText(
                            movie.title,
                            style = if (journal || theatre) Theme.Type.Section else if (compact) Theme.Type.Label else Theme.Type.Body,
                            maxLines = 1,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        display.badgeText?.takeUnless { progressText.contains(it) }?.let { badge ->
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
                        style = Theme.Type.Caption,
                        color = if (display.episodeFinished) Theme.Colors.Accent else Theme.Colors.Secondary,
                        maxLines = Playback.FirstEpisode,
                    )
                    if (record.durationMillis > 0L && !display.episodeFinished) {
                        if (radio) LibraryTuningScale(display.visualProgress, Modifier.fillMaxWidth().height(9.dp))
                        else ThinProgressFraction(display.visualProgress)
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
                    if (ticket) {
                        androidx.compose.foundation.Canvas(Modifier.size(1.dp, 56.dp)) {
                            val step = size.height / 9
                            repeat(9) { i -> drawLine(Theme.Colors.Secondary.copy(alpha = .45f),
                                Offset(0f, step * i), Offset(0f, step * (i + .5f)), 1.dp.toPx()) }
                        }
                    }
                    val playShape = RoundedCornerShape(when {
                        journal || Theme.stylePack == AppStylePack.CONTACT -> 2.dp
                        theatre -> 8.dp
                        else -> Theme.Radius.Pill
                    })
                    Box(
                        Modifier.size(40.dp)
                            .clip(playShape)
                            .background(Theme.Colors.AccentSurface.copy(alpha = if (isDarkCard) 0.82f else 0.94f))
                            .border(Theme.Space.Hairline, Theme.Colors.Accent.copy(alpha = if (isDarkCard) 0.42f else 0.34f), playShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        IconAction("继续观看${movie.title}", Theme.IconPaths.Play, onOpen, tint = Theme.Colors.Accent)
                    }
                }
            }
        }
    }
}
