package com.moying.app

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.StartOffsetType
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp

/** 遵守系统“减弱动画”设置（Settings.Global.ANIMATOR_DURATION_SCALE == 0）。 */
internal val LocalReducedMotion = staticCompositionLocalOf { false }
// 相邻页驻留在组合树内。只让当前可见页面运行持续动画和下拉手势。
internal val LocalPageActive = androidx.compose.runtime.compositionLocalOf { true }

@Composable
internal fun rememberReducedMotion(): Boolean {
    val context = LocalContext.current.applicationContext
    var reduced by remember(context) { mutableStateOf(readReducedMotion(context)) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                reduced = readReducedMotion(context)
            }
        }
        val uri = Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE)
        val registered = runCatching { resolver.registerContentObserver(uri, false, observer); true }.getOrDefault(false)
        onDispose { if (registered) runCatching { resolver.unregisterContentObserver(observer) } }
    }
    return reduced
}

private fun readReducedMotion(context: Context): Boolean = runCatching {
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}.getOrDefault(false)

/**
 * 全应用统一的 iOS 26 灵动 Q 弹液态物理弹簧体系：
 * - Smooth：轻润顺滑（damping 0.86），用于大面积位移与浮层过渡，兼顾克制与弹性呼吸感。
 * - Snappy：灵动回弹（damping 0.68），用于面板切入、控件显隐与拖拽松手。
 * - Bouncy：Q 弹果冻（damping 0.50），用于液态玻璃按钮弹出、图标切换、选中胶囊跳动。
 * - JellyX / JellyY：错相异步双轴果冻弹簧，松手瞬间呈现体积守恒的水滴弹性晃动。
 * - PressDown：瞬时轻软压感（damping 0.72, stiffness 960），触指即有肉感反馈。
 */
internal object AppleMotion {
    fun <T> smooth(visibilityThreshold: T? = null): SpringSpec<T> =
        spring(dampingRatio = 0.86f, stiffness = 400f, visibilityThreshold = visibilityThreshold)

    fun <T> snappy(visibilityThreshold: T? = null): SpringSpec<T> =
        spring(dampingRatio = 0.68f, stiffness = 460f, visibilityThreshold = visibilityThreshold)

    fun <T> bouncy(visibilityThreshold: T? = null): SpringSpec<T> =
        spring(dampingRatio = 0.50f, stiffness = 360f, visibilityThreshold = visibilityThreshold)

    fun <T> jellyX(visibilityThreshold: T? = null): SpringSpec<T> =
        spring(dampingRatio = 0.48f, stiffness = 320f, visibilityThreshold = visibilityThreshold)

    fun <T> jellyY(visibilityThreshold: T? = null): SpringSpec<T> =
        spring(dampingRatio = 0.56f, stiffness = 280f, visibilityThreshold = visibilityThreshold)

    fun <T> pressDown(visibilityThreshold: T? = null): SpringSpec<T> =
        spring(dampingRatio = 0.72f, stiffness = 960f, visibilityThreshold = visibilityThreshold)

    /** 苹果指数衰减动量投射：根据松手瞬时速度（px/s）预测惯性停驻位移。 */
    fun projectMomentum(velocityPxPerSec: Float, decelerationRate: Float = 0.996f): Float =
        (velocityPxPerSec / 1000f) * decelerationRate / (1f - decelerationRate)

    /** 苹果渐进橡皮筋公式：拖出边界时提供柔和递增阻力。 */
    fun rubberBand(overshoot: Float, dimension: Float, constant: Float = 0.55f): Float {
        if (overshoot == 0f || dimension <= 0f) return 0f
        return (overshoot * dimension * constant) / (dimension + constant * kotlin.math.abs(overshoot))
    }

    fun floatSmooth(reduced: Boolean = false) = if (reduced) snap<Float>() else smooth<Float>()
    fun floatSnappy(reduced: Boolean = false) = if (reduced) snap<Float>() else snappy<Float>()
    fun floatBouncy(reduced: Boolean = false) = if (reduced) snap<Float>() else bouncy<Float>()
    fun offsetSmooth(reduced: Boolean = false) = if (reduced) snap<IntOffset>() else smooth<IntOffset>()
    fun offsetSnappy(reduced: Boolean = false) = if (reduced) snap<IntOffset>() else snappy<IntOffset>()
    fun colorSmooth(reduced: Boolean = false) = if (reduced) snap<Color>() else tween<Color>(durationMillis = 300)
}

/** 广域柔和悬浮阴影：深浅色自适应，拉开悬浮玻璃与内容平面的空间层次。 */
internal fun Modifier.appleFloatingShadow(
    shape: Shape,
    elevation: Dp = 18.dp,
): Modifier {
    val ambientAlpha = if (Theme.isDark) 0.42f else 0.14f
    val spotAlpha = if (Theme.isDark) 0.52f else 0.18f
    return shadow(
        elevation = elevation,
        shape = shape,
        clip = false,
        ambientColor = Color.Black.copy(alpha = ambientAlpha),
        spotColor = Color.Black.copy(alpha = spotAlpha),
    )
}

/** 仿苹果 SF Symbols Replace 动效：旧图标缩小淡出，新图标带微弹放大进入。 */
@Composable
internal fun AnimatedSymbolIcon(
    pathData: String,
    modifier: Modifier = Modifier,
    tint: Color = Theme.Colors.Text,
    filled: Boolean = false,
    iconSize: Dp = Theme.Size.Icon,
) {
    val reduced = LocalReducedMotion.current
    AnimatedContent(
        targetState = pathData to filled,
        transitionSpec = {
            if (reduced) {
                fadeIn(tween(90)) togetherWith fadeOut(tween(90))
            } else {
                (fadeIn(AppleMotion.snappy()) + scaleIn(initialScale = 0.64f, animationSpec = AppleMotion.bouncy()))
                    .togetherWith(
                        fadeOut(AppleMotion.pressDown()) + scaleOut(targetScale = 0.64f, animationSpec = AppleMotion.pressDown()),
                    )
            }
        },
        label = "sf-symbol-replace",
        contentAlignment = Alignment.Center,
    ) { (path, isFilled) ->
        AppIcon(pathData = path, modifier = modifier.size(iconSize), tint = tint, filled = isFilled)
    }
}

/** 仿 SwiftUI `.contentTransition(.numericText())`：等宽数字 + 上下平滑滚动切换，倒计时与计数不抖动。 */
@Composable
internal fun RollingNumericText(
    value: Int,
    modifier: Modifier = Modifier,
    prefix: String = "",
    suffix: String = "",
    style: TextStyle = Theme.Type.NumericLabel,
    color: Color = style.color,
) {
    val reduced = LocalReducedMotion.current
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        if (prefix.isNotEmpty()) AppText(prefix, style = style, color = color, maxLines = 1)
        AnimatedContent(
            targetState = value,
            transitionSpec = {
                if (reduced) {
                    fadeIn(tween(80)) togetherWith fadeOut(tween(80))
                } else {
                    val ascending = targetState > initialState
                    ContentTransform(
                        targetContentEnter = slideInVertically(AppleMotion.snappy()) { h -> if (ascending) h else -h } + fadeIn(AppleMotion.snappy()),
                        initialContentExit = slideOutVertically(AppleMotion.snappy()) { h -> if (ascending) -h else h } + fadeOut(AppleMotion.pressDown()),
                        sizeTransform = SizeTransform(clip = false),
                    )
                }
            },
            label = "rolling-numeric",
        ) { target ->
            AppText(target.toString(), style = style.copy(fontFeatureSettings = "tnum"), color = color, maxLines = 1)
        }
        if (suffix.isNotEmpty()) AppText(suffix, style = style, color = color, maxLines = 1)
    }
}

internal const val PosterShimmerDurationMillis = 1250

/** 将不同时间入屏的海报骨架光扫对齐到同一全局相位，让整屏未加载海报同频流动。 */
internal fun posterShimmerInitialOffsetMillis(
    uptimeMillis: Long,
    durationMillis: Int = PosterShimmerDurationMillis,
): Int {
    if (durationMillis <= 0) return 0
    val mod = uptimeMillis % durationMillis.toLong()
    return (if (mod < 0L) mod + durationMillis else mod).toInt()
}

/** 计算瀑布流底部续页骨架数量：先补齐当前末行空位，再追加一整行，保证底部队列始终齐整可见。 */
internal fun paginationSkeletonCount(itemCount: Int, columns: Int): Int {
    if (columns <= 0) return 0
    val safeCount = itemCount.coerceAtLeast(0)
    val padToFullRow = (columns - (safeCount % columns)) % columns
    return padToFullRow + columns
}

private val StaticShimmerState: State<Float> = mutableFloatStateOf(-1f)

/** 仅在挂载且未开启减弱动画时驱动光扫；返回 State 供 draw 阶段读取，滑屏期间零重组。 */
@Composable
internal fun rememberSynchronizedShimmerProgress(active: Boolean): State<Float> {
    val reduced = LocalReducedMotion.current
    if (!active || reduced) return StaticShimmerState
    val startOffsetMillis = remember { posterShimmerInitialOffsetMillis(SystemClock.uptimeMillis()) }
    val transition = rememberInfiniteTransition(label = "poster-shimmer")
    return transition.animateFloat(
        initialValue = -0.6f,
        targetValue = 1.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = PosterShimmerDurationMillis),
            repeatMode = RepeatMode.Restart,
            initialStartOffset = StartOffset(startOffsetMillis, StartOffsetType.FastForward),
        ),
        label = "poster-shimmer-sweep",
    )
}

/** 统一的海报斜向光扫加载底纹（供首屏骨架、翻页续载骨架与未下载完的海报图共用）。 */
@Composable
internal fun Modifier.posterShimmerBackground(
    active: Boolean = true,
    baseFill: Color = Theme.Colors.Elevated.copy(alpha = if (Theme.isDark) 0.44f else 0.56f),
): Modifier {
    val shimmerState = rememberSynchronizedShimmerProgress(active)
    val reduced = LocalReducedMotion.current
    if (!active || reduced) return background(baseFill)
    val sheenColor = Color.White.copy(alpha = if (Theme.isDark) 0.12f else 0.36f)
    return drawWithCache {
        onDrawBehind {
            drawRect(baseFill)
            val progress = shimmerState.value
            val span = size.width * 0.72f
            val centerX = size.width * progress
            drawRect(
                Brush.linearGradient(
                    0f to Color.Transparent,
                    0.5f to sheenColor,
                    1f to Color.Transparent,
                    start = Offset(centerX - span, 0f),
                    end = Offset(centerX + span, size.height * 0.65f),
                ),
            )
        }
    }
}

/** 与三列海报等比例的低对比斜向光扫 Shimmer 骨架占位块（尊重减弱动画设置）。 */
@Composable
internal fun PosterSkeletonCard(modifier: Modifier = Modifier) {
    val baseFill = Theme.Colors.Elevated.copy(alpha = if (Theme.isDark) 0.44f else 0.56f)
    val shimmerMod = Modifier.posterShimmerBackground(active = true, baseFill = baseFill)
    Column(
        modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
    ) {
        Box(
            Modifier.fillMaxWidth()
                .aspectRatio(Theme.Size.CoverAspect)
                .clip(RoundedCornerShape(Theme.PlaygroundGlass.PosterRadius))
                .then(shimmerMod),
        )
        Box(
            Modifier.fillMaxWidth(.86f)
                .height(13.dp)
                .clip(RoundedCornerShape(Theme.Radius.Tag))
                .then(shimmerMod),
        )
        Box(
            Modifier.fillMaxWidth(.62f)
                .height(13.dp)
                .clip(RoundedCornerShape(Theme.Radius.Tag))
                .background(baseFill.copy(alpha = baseFill.alpha * .85f)),
        )
        Box(
            Modifier.fillMaxWidth(.48f)
                .height(10.dp)
                .clip(RoundedCornerShape(Theme.Radius.Tag))
                .background(baseFill.copy(alpha = baseFill.alpha * .68f)),
        )
    }
}
