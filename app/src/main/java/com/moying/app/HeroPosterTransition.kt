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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal data class HeroPosterFlight(
    val id: Long,
    val movieId: String,
    val poster: String,
    val from: Rect,
    val to: Rect,
    val fromRadius: Dp,
    val toRadius: Dp,
    val opening: Boolean,
)

/**
 * 不依赖实验性 SharedElement API 的苹果 TV 式海报放大/回落过渡控制器：
 * 记录网格海报与播放舞台的根坐标，在切页瞬间叠放一张跟手弹簧缩放的飞行封面。
 */
@Stable
internal class HeroTransitionState {
    private val anchors = mutableStateMapOf<String, Rect>()
    var videoBounds by mutableStateOf<Rect?>(null)
        private set
    private var nextId = 0L

    var activeFlight by mutableStateOf<HeroPosterFlight?>(null)
        private set

    fun recordAnchor(movieId: String, rect: Rect) {
        if (!rect.isEmpty && rect.width > 0f && rect.height > 0f) {
            anchors[movieId] = rect
        }
    }

    fun clearAnchor(movieId: String) {
        anchors.remove(movieId)
    }

    fun anchorFor(movieId: String): Rect? = anchors[movieId]

    fun updateVideoStageBounds(rect: Rect) {
        if (!rect.isEmpty && rect.width > 0f && rect.height > 0f) {
            videoBounds = rect
        }
    }

    fun clearVideoStageBounds() {
        videoBounds = null
    }

    fun isHidingAnchor(movieId: String): Boolean = activeFlight?.movieId == movieId

    fun isOpeningMovie(movieId: String): Boolean =
        activeFlight?.let { it.opening && it.movieId == movieId } == true

    fun launchOpen(
        movie: Movie,
        fallbackTarget: Rect,
        reducedMotion: Boolean,
        targetCornerRadius: Dp = 0.dp,
    ): Boolean {
        if (reducedMotion || movie.poster.isBlank()) return false
        val origin = anchors[movie.id]?.takeIf { !it.isEmpty } ?: return false
        val target = videoBounds?.takeIf { !it.isEmpty } ?: fallbackTarget
        if (target.isEmpty) return false
        activeFlight = HeroPosterFlight(
            id = ++nextId,
            movieId = movie.id,
            poster = movie.poster,
            from = origin,
            to = target,
            fromRadius = Theme.PlaygroundGlass.PosterRadius,
            toRadius = targetCornerRadius,
            opening = true,
        )
        return true
    }

    fun launchClose(movie: Movie, reducedMotion: Boolean, sourceCornerRadius: Dp = 0.dp): Boolean {
        if (reducedMotion || movie.poster.isBlank()) return false
        val origin = videoBounds?.takeIf { !it.isEmpty } ?: return false
        val target = anchors[movie.id]?.takeIf { !it.isEmpty } ?: return false
        activeFlight = HeroPosterFlight(
            id = ++nextId,
            movieId = movie.id,
            poster = movie.poster,
            from = origin,
            to = target,
            fromRadius = sourceCornerRadius,
            toRadius = Theme.PlaygroundGlass.PosterRadius,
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

internal fun Modifier.heroPosterAnchor(state: HeroTransitionState?, movieId: String): Modifier =
    if (state == null) this else composed {
        DisposableEffect(state, movieId) {
            onDispose { state.clearAnchor(movieId) }
        }
        onGloballyPositioned { coordinates ->
            state.recordAnchor(movieId, coordinates.boundsInRoot())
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
        state.anchorFor(flight.movieId)?.takeIf { !it.isEmpty } ?: flight.to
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
