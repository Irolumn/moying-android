package com.moying.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** 共享元素与播放舞台封面的统一上三分线裁切重心：避免 2:3 竖版海报放大到 16:9 舞台时裁切人物头部，落地零跳变。 */
internal val HeroPosterAlignment: Alignment = BiasAlignment(0f, -0.22f)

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
    val fallbackPoster: String,
    val from: Rect,
    val to: Rect,
    val fromRadius: Dp,
    val toRadius: Dp,
    val opening: Boolean,
    val closingFrame: ImageBitmap? = null,
)

internal data class HeroFlightPose(
    val rect: Rect,
    val cornerRadiusDp: Float,
    val shadowElevationDp: Float,
    val veilAlpha: Float,
    val closingFrameAlpha: Float,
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
 * 苹果 TV 空间弧线与呼吸投影插值：
 * - 起飞与落位投影均为 0dp，沿正弦钟形曲线在空中浮升至 24dp 峰值再轻落，彻底消除首帧投影硬跳；
 * - 对角线跨越时附带克制微弧上提，视觉更富物理惯性；
 * - 退出飞回时，若携带真实视频尾帧，在前半程（0.06..0.50）丝滑溶解过渡回目标海报。
 */
internal fun evaluateHeroFlightPose(
    from: Rect,
    to: Rect,
    fromRadiusDp: Float,
    toRadiusDp: Float,
    progress: Float,
    opening: Boolean,
    isDark: Boolean,
): HeroFlightPose {
    val t = progress.coerceIn(0f, 1f)
    val bell = sin(t * PI).toFloat().coerceIn(0f, 1f)
    val dx = to.center.x - from.center.x
    val dy = to.center.y - from.center.y
    val travelSpan = min(abs(dx) + abs(dy), 420f)
    val arcLiftY = -travelSpan * 0.032f * bell
    val cx = from.center.x + dx * progress
    val cy = from.center.y + dy * progress + arcLiftY
    val widthPx = (from.width + (to.width - from.width) * progress).coerceAtLeast(1f)
    val heightPx = (from.height + (to.height - from.height) * progress).coerceAtLeast(1f)
    val rect = Rect(
        left = cx - widthPx * 0.5f,
        top = cy - heightPx * 0.5f,
        right = cx + widthPx * 0.5f,
        bottom = cy + heightPx * 0.5f,
    )
    val radius = (fromRadiusDp + (toRadiusDp - fromRadiusDp) * t).coerceAtLeast(0f)
    val shadowElevation = bell * 24f
    val veilAlpha = bell * (if (isDark) 0.22f else 0.12f)
    val closingFrameAlpha = if (opening) 0f else (1f - ((t - 0.06f) / 0.44f).coerceIn(0f, 1f))
    return HeroFlightPose(
        rect = rect,
        cornerRadiusDp = radius,
        shadowElevationDp = shadowElevation,
        veilAlpha = veilAlpha,
        closingFrameAlpha = closingFrameAlpha,
    )
}

/**
 * 不依赖实验性 SharedElement API 的苹果 TV 式海报放大/回落过渡控制器：
 * - 按 `(slot, movieId)` 多槽位记录全部入口（grid / hero / compact-resume / recent-list / spotlight / history / favorites / details / mini-player）；
 * - 内置视口边界守卫过滤离屏 Pager 锚点；
 * - 记录中途实时飞行矩形，支持飞行途中按返回键或重入无缝就地折返；
 * - 锁定图源并在退出时支持真实视频尾帧交叉淡化回归。
 */
@Stable
internal class HeroTransitionState {
    private val anchors = mutableStateMapOf<HeroAnchorKey, HeroAnchorSpec>()
    private var pendingSlot: String? = null
    private var lastOpenedSlot: String? = null
    private var lastOpenedMovieId: String? = null
    private var lastOpenedArtwork: String? = null
    internal var currentFlightRect: Rect? = null
    internal var currentFlightRadiusDp: Float? = null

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

    fun openedArtworkFor(movieId: String): String? =
        if (lastOpenedMovieId == movieId) lastOpenedArtwork?.takeIf { it.isNotBlank() } else null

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
        val interruptedSame = activeFlight?.let { !it.opening && it.movieId == movie.id } == true
        val startRect = if (interruptedSame) currentFlightRect?.takeIf { !it.isEmpty } ?: spec.rect else spec.rect
        val startRadius = if (interruptedSame) currentFlightRadiusDp?.dp ?: spec.cornerRadius else spec.cornerRadius
        lastOpenedSlot = slot
        lastOpenedMovieId = movie.id
        lastOpenedArtwork = artwork
        activeFlight = HeroPosterFlight(
            id = ++nextId,
            slot = slot,
            movieId = movie.id,
            poster = artwork,
            fallbackPoster = movie.poster,
            from = startRect,
            to = target,
            fromRadius = startRadius,
            toRadius = targetCornerRadius,
            opening = true,
            closingFrame = null,
        )
        return true
    }

    fun launchClose(
        movie: Movie,
        reducedMotion: Boolean,
        sourceCornerRadius: Dp = 0.dp,
        closingFrame: ImageBitmap? = null,
    ): Boolean {
        if (reducedMotion) return false
        val interruptedSame = activeFlight?.let { it.opening && it.movieId == movie.id } == true
        val origin = if (interruptedSame) {
            currentFlightRect?.takeIf { !it.isEmpty } ?: videoBounds?.takeIf { !it.isEmpty }
        } else {
            videoBounds?.takeIf { !it.isEmpty }
        } ?: return false
        val (slot, spec) = anchorSpecFor(movie.id, lastOpenedSlot) ?: return false
        val artwork = spec.artwork.ifBlank { movie.poster }
        if (artwork.isBlank()) return false
        val startRadius = if (interruptedSame) currentFlightRadiusDp?.dp ?: sourceCornerRadius else sourceCornerRadius
        activeFlight = HeroPosterFlight(
            id = ++nextId,
            slot = slot,
            movieId = movie.id,
            poster = artwork,
            fallbackPoster = movie.poster,
            from = origin,
            to = spec.rect,
            fromRadius = startRadius,
            toRadius = spec.cornerRadius,
            opening = false,
            closingFrame = if (interruptedSame) null else closingFrame,
        )
        return true
    }

    fun finish(id: Long) {
        if (activeFlight?.id == id) {
            activeFlight = null
            currentFlightRect = null
            currentFlightRadiusDp = null
        }
    }
}

@Composable
internal fun rememberHeroTransitionState(): HeroTransitionState = remember { HeroTransitionState() }

/**
 * 为任意海报容器注册共享元素锚点，并在该槽位起飞/回落期间自动隐身底层原图杜绝重影双卡。
 * 对包含标题/指示点等复合物料的容器可设 `hideWhileFlying = false`。
 */
internal fun Modifier.heroPosterAnchor(
    state: HeroTransitionState?,
    movieId: String,
    slot: String = "grid",
    artwork: String = "",
    cornerRadius: Dp = Theme.PlaygroundGlass.PosterRadius,
    hideWhileFlying: Boolean = true,
): Modifier =
    if (state == null) this else composed {
        DisposableEffect(state, slot, movieId) {
            onDispose { state.clearAnchor(movieId, slot) }
        }
        onGloballyPositioned { coordinates ->
            state.recordAnchor(movieId, coordinates.boundsInRoot(), slot, artwork, cornerRadius)
        }.graphicsLayer {
            if (hideWhileFlying) {
                alpha = if (state.isHidingAnchor(movieId, slot)) 0f else 1f
            }
        }
    }

@Composable
internal fun HeroPosterOverlay(state: HeroTransitionState, modifier: Modifier = Modifier) {
    val flight = state.activeFlight ?: return
    val progress = remember(flight.id) { Animatable(0f) }
    val density = LocalDensity.current
    val isDark = Theme.isDark
    // 飞跃期间锁定源图已解码的缓存位图（双级兜底），彻底杜绝缩放跨桶反复解码卡顿。
    val frozenBitmap = remember(flight.id, flight.poster, flight.fallbackPoster) {
        PosterLoader.peek(flight.poster)
            ?: flight.fallbackPoster.takeIf { it.isNotBlank() && it != flight.poster }?.let(PosterLoader::peek)
    }
    LaunchedEffect(flight.id) {
        val spec = if (flight.opening) {
            ColorOs17Motion.springSpec<Float>(
                response = ColorOs17Motion.HeroExpandResponse,
                bounce = ColorOs17Motion.HeroExpandBounce,
            )
        } else {
            ColorOs17Motion.springSpec<Float>(
                response = ColorOs17Motion.HeroCollapseResponse,
                bounce = ColorOs17Motion.HeroCollapseBounce,
            )
        }
        progress.animateTo(1f, spec)
        state.finish(flight.id)
    }

    fun currentPose(): HeroFlightPose {
        val liveTarget = if (flight.opening) {
            state.videoBounds?.takeIf { !it.isEmpty } ?: flight.to
        } else {
            state.anchorFor(flight.movieId, flight.slot)
                ?.takeIf { isHeroAnchorVisibleInViewport(it, state.viewportSize) }
                ?: flight.to
        }
        return evaluateHeroFlightPose(
            from = flight.from,
            to = liveTarget,
            fromRadiusDp = flight.fromRadius.value,
            toRadiusDp = flight.toRadius.value,
            progress = progress.value,
            opening = flight.opening,
            isDark = isDark,
        )
    }

    // 进度读取完全延后至 Layout 与 Draw 阶段，整段 120Hz 飞跃零 Compose 重组。
    Layout(
        modifier = modifier
            .fillMaxSize()
            .drawBehind {
                val veil = currentPose().veilAlpha
                if (veil > 0.002f) {
                    drawRect(Color.Black.copy(alpha = veil))
                }
            },
        content = {
            Box(Modifier.fillMaxSize()) {
                if (frozenBitmap != null) {
                    Image(
                        bitmap = frozenBitmap,
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        alignment = HeroPosterAlignment,
                    )
                } else {
                    AssetImage(
                        asset = flight.poster,
                        description = "",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                        alignment = HeroPosterAlignment,
                    )
                }
                val closingBmp = flight.closingFrame
                if (closingBmp != null) {
                    Image(
                        bitmap = closingBmp,
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = currentPose().closingFrameAlpha
                            },
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.Center,
                    )
                }
            }
        },
    ) { measurables, constraints ->
        val pose = currentPose()
        state.currentFlightRect = pose.rect
        state.currentFlightRadiusDp = pose.cornerRadiusDp
        val w = pose.rect.width.roundToInt().coerceAtLeast(1)
        val h = pose.rect.height.roundToInt().coerceAtLeast(1)
        val card = measurables.first().measure(Constraints.fixed(w, h))
        val cornerPx = pose.cornerRadiusDp.dp.toPx()
        val elevationPx = pose.shadowElevationDp.dp.toPx()
        val cardShape = RoundedCornerShape(cornerPx)
        layout(constraints.maxWidth, constraints.maxHeight) {
            card.placeWithLayer(pose.rect.left.roundToInt(), pose.rect.top.roundToInt()) {
                translationX = pose.rect.left - pose.rect.left.roundToInt()
                translationY = pose.rect.top - pose.rect.top.roundToInt()
                shadowElevation = elevationPx
                shape = cardShape
                clip = true
                ambientShadowColor = Color.Black.copy(alpha = if (isDark) 0.55f else 0.24f)
                spotShadowColor = Color.Black.copy(alpha = if (isDark) 0.70f else 0.32f)
            }
        }
    }
}
