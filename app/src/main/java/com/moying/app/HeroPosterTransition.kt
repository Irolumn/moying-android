package com.moying.app

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal data class HeroAnchorKey(
    val slot: String,
    val movieId: String,
)

internal data class HeroAnchorSpec(
    val rect: Rect,
    val artwork: String = "",
    val cornerRadius: Dp = Theme.PlaygroundGlass.PosterRadius,
)

internal data class HeroPosterFlight(
    val id: Long,
    val slot: String,
    val movieId: String,
    val poster: String,
    val from: Rect,
    val to: Rect,
    val fromRadius: Dp,
    val toRadius: Dp,
    val opening: Boolean,
)

/** 判断锚点矩形是否真实落在当前可视视口内（过滤 HorizontalPager 两侧离屏页及已滚出屏幕的网格卡片）。 */
internal fun isHeroAnchorVisibleInViewport(rect: Rect, viewport: Size): Boolean {
    if (rect.isEmpty || rect.width <= 0f || rect.height <= 0f) return false
    if (viewport.width <= 0f || viewport.height <= 0f) return true
    val clippedLeft = rect.left.coerceIn(0f, viewport.width)
    val clippedRight = rect.right.coerceIn(0f, viewport.width)
    val clippedTop = rect.top.coerceIn(0f, viewport.height)
    val clippedBottom = rect.bottom.coerceIn(0f, viewport.height)
    val visibleW = (clippedRight - clippedLeft).coerceAtLeast(0f)
    val visibleH = (clippedBottom - clippedTop).coerceAtLeast(0f)
    return visibleW >= rect.width * 0.25f && visibleH >= rect.height * 0.25f
}

/**
 * 不依赖实验性 SharedElement API 的苹果 TV 式海报放大/回落过渡控制器：
 * 按 `(slot, movieId)` 多槽位记录网格、续播 Hero、精简续播条、历史、收藏与详情锚点的真实图源与圆角，
 * 结合视口边界守卫彻底杜绝跨页离屏锚点劫持飞行轨迹，并在飞跃期间锁定已解码位图杜绝跨桶反复解码。
 */
@Stable
internal class HeroTransitionState {
    private val anchors = mutableStateMapOf<HeroAnchorKey, HeroAnchorSpec>()
    private var pendingSlot: String? = null
    private var lastOpenedSlot: String? = null
    var viewportSize by mutableStateOf(Size.Zero)
        private set
    var videoBounds by mutableStateOf<Rect?>(null)
        private set
    private var nextId = 0L

    var activeFlight by mutableStateOf<HeroPosterFlight?>(null)
        private set

    fun updateViewportSize(size: Size) {
        if (size.width > 0f && size.height > 0f) {
            viewportSize = size
        }
    }

    fun selectNextSlot(slot: String) {
        pendingSlot = slot
    }

    fun recordAnchor(
        movieId: String,
        rect: Rect,
        slot: String = "grid",
        artwork: String = "",
        cornerRadius: Dp = Theme.PlaygroundGlass.PosterRadius,
    ) {
        if (!rect.isEmpty && rect.width > 0f && rect.height > 0f) {
            anchors[HeroAnchorKey(slot, movieId)] = HeroAnchorSpec(rect, artwork, cornerRadius)
        }
    }

    fun clearAnchor(movieId: String, slot: String = "grid") {
        anchors.remove(HeroAnchorKey(slot, movieId))
    }

    fun anchorSpecFor(movieId: String, preferredSlot: String? = null): Pair<String, HeroAnchorSpec>? {
        if (preferredSlot != null) {
            anchors[HeroAnchorKey(preferredSlot, movieId)]
                ?.takeIf { isHeroAnchorVisibleInViewport(it.rect, viewportSize) }
                ?.let { return preferredSlot to it }
        }
        return anchors.entries
            .firstOrNull { it.key.movieId == movieId && isHeroAnchorVisibleInViewport(it.value.rect, viewportSize) }
            ?.let { it.key.slot to it.value }
    }

    fun anchorFor(movieId: String, preferredSlot: String? = null): Rect? =
        anchorSpecFor(movieId, preferredSlot)?.second?.rect

    fun updateVideoStageBounds(rect: Rect) {
        if (!rect.isEmpty && rect.width > 0f && rect.height > 0f) {
            videoBounds = rect
        }
    }

    fun clearVideoStageBounds() {
        videoBounds = null
    }

    fun isHidingAnchor(movieId: String, slot: String = "grid"): Boolean =
        activeFlight?.let { it.movieId == movieId && it.slot == slot } == true

    fun isOpeningMovie(movieId: String): Boolean =
        activeFlight?.let { it.opening && it.movieId == movieId } == true

    fun launchOpen(
        movie: Movie,
        fallbackTarget: Rect,
        reducedMotion: Boolean,
        targetCornerRadius: Dp = 0.dp,
        preferredSlot: String? = null,
    ): Boolean {
        val chosenSlot = preferredSlot ?: pendingSlot
        pendingSlot = null
        if (reducedMotion) return false
        val (slot, spec) = anchorSpecFor(movie.id, chosenSlot) ?: return false
        val artwork = spec.artwork.ifBlank { movie.poster }
        if (artwork.isBlank()) return false
        val target = videoBounds?.takeIf { !it.isEmpty } ?: fallbackTarget
        if (target.isEmpty) return false
        lastOpenedSlot = slot
        activeFlight = HeroPosterFlight(
            id = ++nextId,
            slot = slot,
            movieId = movie.id,
            poster = artwork,
            from = spec.rect,
            to = target,
            fromRadius = spec.cornerRadius,
            toRadius = targetCornerRadius,
            opening = true,
        )
        return true
    }

    fun launchClose(movie: Movie, reducedMotion: Boolean, sourceCornerRadius: Dp = 0.dp): Boolean {
        if (reducedMotion) return false
        val origin = videoBounds?.takeIf { !it.isEmpty } ?: return false
        val (slot, spec) = anchorSpecFor(movie.id, lastOpenedSlot) ?: return false
        val artwork = spec.artwork.ifBlank { movie.poster }
        if (artwork.isBlank()) return false
        activeFlight = HeroPosterFlight(
            id = ++nextId,
            slot = slot,
            movieId = movie.id,
            poster = artwork,
            from = origin,
            to = spec.rect,
            fromRadius = sourceCornerRadius,
            toRadius = spec.cornerRadius,
            opening = false,
        )
        return true
    }

    fun finish(id: Long) {
        if (activeFlight?.id == id) activeFlight = null
    }
}

@Composable
internal fun rememberHeroTransitionState(): HeroTransitionState = remember { HeroTransitionState() }

internal fun Modifier.heroPosterAnchor(
    state: HeroTransitionState?,
    movieId: String,
    slot: String = "grid",
    artwork: String = "",
    cornerRadius: Dp = Theme.PlaygroundGlass.PosterRadius,
): Modifier =
    if (state == null) this else composed {
        DisposableEffect(state, slot, movieId) {
            onDispose { state.clearAnchor(movieId, slot) }
        }
        onGloballyPositioned { coordinates ->
            state.recordAnchor(movieId, coordinates.boundsInRoot(), slot, artwork, cornerRadius)
        }
    }

@Composable
internal fun HeroPosterOverlay(state: HeroTransitionState, modifier: Modifier = Modifier) {
    val flight = state.activeFlight ?: return
    val progress = remember(flight.id) { Animatable(0f) }
    val density = LocalDensity.current
    // 飞跃期间锁定源图已解码的缓存位图，避免逐帧尺寸缩放跨过 64px 桶反复触发解码卡顿。
    val frozenBitmap = remember(flight.id, flight.poster) { PosterLoader.peek(flight.poster) }
    LaunchedEffect(flight.id) {
        progress.animateTo(1f, AppleMotion.smooth())
        state.finish(flight.id)
    }
    val t = progress.value.coerceIn(0f, 1f)
    val liveTarget = if (flight.opening) {
        state.videoBounds?.takeIf { !it.isEmpty } ?: flight.to
    } else {
        state.anchorFor(flight.movieId, flight.slot)
            ?.takeIf { isHeroAnchorVisibleInViewport(it, state.viewportSize) }
            ?: flight.to
    }
    val left = flight.from.left + (liveTarget.left - flight.from.left) * t
    val top = flight.from.top + (liveTarget.top - flight.from.top) * t
    val widthPx = (flight.from.width + (liveTarget.width - flight.from.width) * t).coerceAtLeast(1f)
    val heightPx = (flight.from.height + (liveTarget.height - flight.from.height) * t).coerceAtLeast(1f)
    val radius = flight.fromRadius + (flight.toRadius - flight.fromRadius) * t
    // 展开与回落全程保持不透明，落地瞬间与底层同构海报无接缝交接，避免提前淡出露出黑底。
    val shadowElevation = ((1f - t) * 24f).coerceAtLeast(0f).dp
    val shape = RoundedCornerShape(radius)
    Box(modifier.fillMaxSize()) {
        Box(
            Modifier.offset { IntOffset(left.roundToInt(), top.roundToInt()) }
                .size(with(density) { widthPx.toDp() }, with(density) { heightPx.toDp() })
                .then(if (shadowElevation > 0.5.dp) Modifier.appleFloatingShadow(shape, elevation = shadowElevation) else Modifier)
                .clip(shape),
        ) {
            if (frozenBitmap != null) {
                Image(
                    bitmap = frozenBitmap,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            } else {
                AssetImage(
                    asset = flight.poster,
                    description = "",
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop,
                )
            }
        }
    }
}
