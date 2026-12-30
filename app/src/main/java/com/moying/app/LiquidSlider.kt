/*
 * Copyright 2025 Kyant
 * Licensed under the Apache License, Version 2.0.
 * http://www.apache.org/licenses/LICENSE-2.0
 * Distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND.
 * Full license: assets/licenses/Kyant-Backdrop-Apache-2.0.txt.
 *
 * Modified 2026-11-03 for Moying. Adapted LiquidSlider and DampedDragAnimation
 * from Kyant0/AndroidLiquidGlass, commit 65ab177e90e5c1d8c62e70cf7755841982da65f6.
 * Uses stable Compose APIs and the app's existing backdrop renderer.
 */
package com.moying.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import kotlin.math.roundToLong

/** 进度条纵向拖拽精细倍速档位（模拟主流专业播放器上滑精调手感）。 */
enum class ScrubPrecision(val scale: Float, val label: String?) {
    NORMAL(1.0f, null),
    FINE(0.25f, "0.25× 精细调节"),
    ULTRA_FINE(0.10f, "0.1× 逐秒精调"),
}

/** 进度条语义化视觉标记：区分片头阴影区间、片尾阴影区间与金色菱形精彩书签。 */
data class SeekTrackMarkers(
    val introEndFraction: Float? = null,
    val outroStartFraction: Float? = null,
    val bookmarkFractions: List<Float> = emptyList(),
) {
    val isEmpty: Boolean
        get() = introEndFraction == null && outroStartFraction == null && bookmarkFractions.isEmpty()

    fun labelNear(fraction: Float, tolerance: Float = 0.015f): String? = when {
        introEndFraction != null && abs(fraction - introEndFraction) <= tolerance -> "片头结束"
        outroStartFraction != null && abs(fraction - outroStartFraction) <= tolerance -> "片尾起点"
        bookmarkFractions.any { abs(fraction - it) <= tolerance } -> "精彩书签"
        else -> null
    }
}

internal fun resolveScrubPrecision(verticalDriftDp: Float): ScrubPrecision = when {
    verticalDriftDp >= 92f -> ScrubPrecision.ULTRA_FINE
    verticalDriftDp >= 36f -> ScrubPrecision.FINE
    else -> ScrubPrecision.NORMAL
}

internal fun advanceScrubFraction(
    currentFraction: Float,
    stepDxPx: Float,
    usableWidthPx: Float,
    isLtr: Boolean,
    precision: ScrubPrecision,
): Float {
    if (usableWidthPx <= 0f || !stepDxPx.isFinite()) return currentFraction.coerceIn(0f, 1f)
    val direction = if (isLtr) 1f else -1f
    return (currentFraction + direction * (stepDxPx / usableWidthPx) * precision.scale).coerceIn(0f, 1f)
}

/** 液态玻璃与二次元皮肤通用进度滑块：支持边缘防误触、纵向拉升精细倍速寻帧、语义化片头/片尾/书签标记与静止零帧率休眠。 */
@Composable
fun LiquidSlider(
    position: Long,
    duration: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    bufferedPosition: Long = Playback.Start,
    trackOffset: Dp = Theme.Space.None,
    contentLabel: String = "播放进度",
    describeValue: ((Long) -> String)? = null,
    onPreviewChange: ((Long?) -> Unit)? = null,
    detentFractions: List<Float> = emptyList(),
    markerFractions: List<Float> = emptyList(),
    showTimeBubble: Boolean = false,
    skin: SliderSkin = Theme.effectiveSliderSkin,
    animateFlow: Boolean = false,
    trackMarkers: SeekTrackMarkers = SeekTrackMarkers(),
    onPrecisionChange: ((ScrubPrecision) -> Unit)? = null,
) {
    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val feedback = LocalInteractionHaptics.current
    val reducedMotion = LocalReducedMotion.current
    val resolvedSkin = if (skin == SliderSkin.FOLLOW_THEME) Theme.stylePack.defaultSliderSkin else skin
    val useAnimatedSkin = resolvedSkin != SliderSkin.LIQUID_GLASS
    val enabled = hasKnownDuration(duration)
    val externalFraction = sliderFraction(position, duration)
    val bufferedFraction = sliderFraction(bufferedPosition, duration)
    var previewFraction by remember(duration) { mutableFloatStateOf(externalFraction) }
    var dragStartPosition by remember(duration) { mutableStateOf(position) }
    var tracking by remember(duration) { mutableStateOf(false) }
    var expanded by remember(duration) { mutableStateOf(false) }
    var pendingSeek by remember(duration) { mutableStateOf<Long?>(null) }
    var dragVelocity by remember(duration) { mutableFloatStateOf(Theme.Size.EmptyFraction) }
    var scrubPrecision by remember(duration) { mutableStateOf(ScrubPrecision.NORMAL) }
    val targetFraction = if (tracking) previewFraction else pendingSeek?.let { sliderFraction(it, duration) } ?: externalFraction
    val latestSeek by rememberUpdatedState(onSeek)
    val latestPreviewChange by rememberUpdatedState(onPreviewChange)
    val latestPrecisionChange by rememberUpdatedState(onPrecisionChange)
    val latestFraction by rememberUpdatedState(targetFraction)
    val latestDetents by rememberUpdatedState(detentFractions)
    val latestPosition by rememberUpdatedState(position)

    // 控制器可能下一次轮询才报告新位置；保留松手预览，避免滑块先弹回旧播放位置。
    LaunchedEffect(position, pendingSeek, tracking) {
        val pending = pendingSeek
        if (!tracking && pending != null &&
            abs(position.toDouble() - pending.toDouble()) <= Theme.SliderGlass.SeekAcknowledgementMillis
        ) pendingSeek = null
    }
    LaunchedEffect(pendingSeek) {
        if (pendingSeek != null) {
            delay(Theme.SliderGlass.SeekTimeoutMillis)
            pendingSeek = null
        }
    }

    val animatedFraction = animateFloatAsState(
        targetFraction,
        spring(Theme.SliderGlass.ValueDamping, Theme.SliderGlass.ValueStiffness, Theme.SliderGlass.ValueThreshold),
        label = "catalog-slider-position",
    )
    val press = animateFloatAsState(
        if (expanded) Theme.Size.FullFraction else Theme.Size.EmptyFraction,
        spring(Theme.SliderGlass.PressDamping, Theme.SliderGlass.PressStiffness, Theme.SliderGlass.ScaleThreshold),
        label = "catalog-slider-glass",
    )
    val scaleX = animateFloatAsState(
        if (expanded) Theme.SliderGlass.PressedScale else Theme.SliderGlass.RestScale,
        spring(Theme.SliderGlass.ScaleXDamping, Theme.SliderGlass.ScaleStiffness, Theme.SliderGlass.ScaleThreshold),
        label = "catalog-slider-scale-x",
    )
    val scaleY = animateFloatAsState(
        if (expanded) Theme.SliderGlass.PressedScale else Theme.SliderGlass.RestScale,
        spring(Theme.SliderGlass.ScaleYDamping, Theme.SliderGlass.ScaleStiffness, Theme.SliderGlass.ScaleThreshold),
        label = "catalog-slider-scale-y",
    )
    val velocity = animateFloatAsState(
        if (tracking) dragVelocity else Theme.Size.EmptyFraction,
        spring(Theme.SliderGlass.VelocityDamping, Theme.SliderGlass.VelocityStiffness, Theme.SliderGlass.VelocityThreshold),
        label = "catalog-slider-velocity",
    )
    val trailState = rememberSliderTrailState(resolvedSkin, tracking, reducedMotion)
    val thumbSprite = if (useAnimatedSkin) rememberSliderThumbSprite(resolvedSkin) else null
    var flowSeconds by remember(resolvedSkin, enabled, reducedMotion) { mutableFloatStateOf(0f) }
    val runFlow = enabled && !reducedMotion && LocalPageActive.current &&
        (animateFlow || tracking) &&
        androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(resolvedSkin, runFlow) {
        if (!runFlow) {
            flowSeconds = 0f
            return@LaunchedEffect
        }
        var startNanos = 0L
        while (true) {
            val now = withFrameNanos { it }
            if (startNanos == 0L) startNanos = now
            flowSeconds = (now - startNanos) / 1_000_000_000f
            // 装饰微粒按约 20Hz 更新，拖动和滑块位置仍使用独立的逐帧动画。
            kotlinx.coroutines.delay(40L)
        }
    }
    LaunchedEffect(tracking, targetFraction, expanded) {
        if (!tracking && expanded) {
            // 与上游相同，位置接近目标后才释放玻璃的膨胀形变。
            withFrameNanos { }
            snapshotFlow { abs(animatedFraction.value - targetFraction) }
                .first { it <= Theme.SliderGlass.ReleaseSettleFraction }
            expanded = false
        }
    }

    fun submit(fraction: Float, confirm: Boolean) {
        if (!enabled || !fraction.isFinite()) return
        val bounded = fraction.coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
        val target = (duration.toDouble() * bounded).roundToLong().coerceIn(Playback.Start, duration)
        previewFraction = bounded
        pendingSeek = target
        expanded = true
        if (confirm) feedback.confirm()
        latestSeek(target)
    }

    BoxWithConstraints(
        contentAlignment = AbsoluteAlignment.TopLeft,
        modifier = modifier.fillMaxWidth().height(Theme.Size.SeekHeight)
            .systemGestureExclusion()
            .semantics {
                val value = if (enabled) {
                    (duration.toDouble() * targetFraction).roundToLong().coerceIn(Playback.Start, duration)
                } else {
                    position.coerceAtLeast(Playback.Start)
                }
                contentDescription = contentLabel
                stateDescription = describeValue?.invoke(value)
                    ?: formatSeekAccessibilityState(position, duration, targetFraction)
                progressBarRangeInfo = ProgressBarRangeInfo(targetFraction, Theme.Size.EmptyFraction..Theme.Size.FullFraction)
                if (!enabled) disabled()
                setProgress { requested ->
                    if (enabled && requested.isFinite()) {
                        feedback.tap()
                        submit(requested, confirm = false)
                        true
                    } else false
                }
            }
            .onKeyEvent { event ->
                if (!enabled || event.type != KeyEventType.KeyDown) false else {
                    val target = when (event.key) {
                        Key.DirectionLeft -> latestFraction + if (isLtr) -Theme.SliderGlass.KeyboardStep else Theme.SliderGlass.KeyboardStep
                        Key.DirectionRight -> latestFraction + if (isLtr) Theme.SliderGlass.KeyboardStep else -Theme.SliderGlass.KeyboardStep
                        Key.DirectionUp -> latestFraction + Theme.SliderGlass.KeyboardStep
                        Key.DirectionDown -> latestFraction - Theme.SliderGlass.KeyboardStep
                        Key.MoveHome -> Theme.Size.EmptyFraction
                        Key.MoveEnd -> Theme.Size.FullFraction
                        else -> null
                    }
                    if (target != null) {
                        feedback.tap()
                        submit(target, confirm = false)
                        true
                    } else false
                }
            }
            .focusable(enabled)
            .pointerInput(duration, isLtr, enabled) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (size.width <= 0 || size.height <= 0) return@awaitEachGesture
                    // 进度条独占本次按下，避免播放器把按住滑块识别成临时三倍速。
                    down.consume()
                    val compactScale = minOf(Theme.Size.FullFraction,
                        size.height / (Theme.SliderGlass.ThumbHeight * Theme.SliderGlass.PressedScale).toPx())
                    val radius = minOf(Theme.SliderGlass.TrackHeight.toPx() * compactScale,
                        size.width.toFloat()) * Theme.Size.CenterFraction
                    val usableWidth = (size.width - radius / Theme.Size.CenterFraction)
                        .coerceAtLeast(Theme.Size.FullFraction)
                    fun fractionAt(x: Float): Float {
                        val physical = ((x - radius) / usableWidth)
                            .coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                        return if (isLtr) physical else Theme.Size.FullFraction - physical
                    }
                    val startFraction = latestFraction
                    val maximumScaleX = Theme.SliderGlass.PressedScale /
                        (Theme.Size.FullFraction - Theme.SliderGlass.MaxVelocityDistortion)
                    val thumbWidth = minOf(Theme.SliderGlass.ThumbWidth.toPx() * compactScale,
                        size.width / maximumScaleX)
                    val halfThumb = thumbWidth * sliderScaleX(scaleX.value, velocity.value) * Theme.Size.CenterFraction
                    val visibleFraction = if (isLtr) animatedFraction.value else Theme.Size.FullFraction - animatedFraction.value
                    val visibleCenter = (radius + usableWidth * visibleFraction)
                        .coerceIn(halfThumb, (size.width - halfThumb).coerceAtLeast(halfThumb))
                    val grabbedThumb = abs(down.position.x - visibleCenter) <= halfThumb
                    val tracker = VelocityTracker().also { it.addPosition(down.uptimeMillis, down.position) }
                    var dragged = false
                    var completed = false
                    var lastPointerX = down.position.x
                    var activePrecision = ScrubPrecision.NORMAL
                    previewFraction = startFraction
                    dragStartPosition = latestPosition
                    pendingSeek = null
                    tracking = true
                    expanded = true
                    dragVelocity = Theme.Size.EmptyFraction
                    scrubPrecision = ScrubPrecision.NORMAL
                    latestPrecisionChange?.invoke(ScrubPrecision.NORMAL)
                    feedback.tap()
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed || event.changes.any { it.id != down.id && it.pressed }) break
                            val delta = change.position - down.position
                            if (!dragged && abs(delta.y) > viewConfiguration.touchSlop && abs(delta.y) > abs(delta.x)) break
                            if (!change.pressed) {
                                change.consume()
                                if (dragged) {
                                    submit(previewFraction, confirm = true)
                                } else {
                                    submit(fractionAt(change.position.x), confirm = false)
                                }
                                completed = true
                                break
                            }
                            tracker.addPosition(change.uptimeMillis, change.position)
                            if (!dragged && abs(delta.x) > viewConfiguration.touchSlop) {
                                dragged = true
                                previewFraction = if (grabbedThumb) {
                                    advanceScrubFraction(startFraction, delta.x, usableWidth, isLtr, ScrubPrecision.NORMAL)
                                } else {
                                    fractionAt(change.position.x)
                                }
                                lastPointerX = change.position.x
                            }
                            if (dragged) {
                                change.consume()
                                val direction = if (isLtr) Theme.Size.FullFraction else -Theme.Size.FullFraction
                                val verticalDriftDp = with(density) { abs(change.position.y - down.position.y).toDp().value }
                                val nextPrecision = resolveScrubPrecision(verticalDriftDp)
                                if (nextPrecision != activePrecision) {
                                    activePrecision = nextPrecision
                                    scrubPrecision = nextPrecision
                                    latestPrecisionChange?.invoke(nextPrecision)
                                    feedback.detent()
                                }
                                val stepDx = change.position.x - lastPointerX
                                lastPointerX = change.position.x
                                val previousFraction = previewFraction
                                previewFraction = advanceScrubFraction(
                                    currentFraction = previewFraction,
                                    stepDxPx = stepDx,
                                    usableWidthPx = usableWidth,
                                    isLtr = isLtr,
                                    precision = activePrecision,
                                )
                                // 拖过 10% 刻度、片头结束点、片尾起点或书签时给予轻刻度触感。
                                val low = minOf(previousFraction, previewFraction)
                                val high = maxOf(previousFraction, previewFraction)
                                if (high > low && latestDetents.any { it in low..high }) {
                                    feedback.detent()
                                }
                                latestPreviewChange?.invoke((duration.toDouble() * previewFraction).roundToLong())
                                dragVelocity = tracker.calculateVelocity().x / usableWidth * direction * activePrecision.scale
                            }
                        }
                    } finally {
                        // ACTION_CANCEL、第二根手指、父级抢占与协程取消均不提交定位。
                        if (!completed) {
                            pendingSeek = null
                            latestPreviewChange?.invoke(null)
                        }
                        tracking = false
                        dragVelocity = Theme.Size.EmptyFraction
                        scrubPrecision = ScrubPrecision.NORMAL
                        latestPrecisionChange?.invoke(ScrubPrecision.NORMAL)
                    }
                }
            },
    ) {
        val widthPx = constraints.maxWidth.toFloat()
        val heightPx = constraints.maxHeight.toFloat()
        if (widthPx <= Theme.Size.EmptyFraction || heightPx <= Theme.Size.EmptyFraction) return@BoxWithConstraints
        val heightScale = minOf(Theme.Size.FullFraction,
            heightPx / with(density) { (Theme.SliderGlass.ThumbHeight * Theme.SliderGlass.PressedScale).toPx() })
        val trackHeightPx = minOf(with(density) { Theme.SliderGlass.TrackHeight.toPx() } * heightScale, widthPx)
        val trackStart = trackHeightPx * Theme.Size.CenterFraction
        val trackEnd = (widthPx - trackStart).coerceAtLeast(trackStart)
        val trackWidth = trackEnd - trackStart
        val trackY = (heightPx * Theme.Size.CenterFraction + with(density) { trackOffset.toPx() })
            .coerceIn(trackStart, (heightPx - trackStart).coerceAtLeast(trackStart))
        val thumbHeightPx = with(density) { Theme.SliderGlass.ThumbHeight.toPx() } * heightScale
        val restThumbHeightPx = with(density) { Theme.SliderGlass.RestThumbHeight.toPx() } * heightScale
        val maximumScaleX = Theme.SliderGlass.PressedScale /
            (Theme.Size.FullFraction - Theme.SliderGlass.MaxVelocityDistortion)
        val thumbWidthPx = minOf(with(density) { Theme.SliderGlass.ThumbWidth.toPx() } * heightScale,
            widthPx / maximumScaleX)
        val restThumbWidthPx = minOf(with(density) { Theme.SliderGlass.RestThumbWidth.toPx() } * heightScale, thumbWidthPx)
        val restRatioX = (restThumbWidthPx / thumbWidthPx.coerceAtLeast(1f)).coerceIn(0.25f, 1f)
        val restRatioY = (restThumbHeightPx / thumbHeightPx.coerceAtLeast(1f)).coerceIn(0.35f, 1f)
        val trackColor = Theme.SliderGlass.TrackColor
        val playedColor = Theme.SliderGlass.ProgressColor
        val bufferColor = Theme.Colors.Buffered
        val isDarkTrack = Theme.isDark
        val conicLightPainter = remember { ConicLightTrackPainter() }

        fun physicalX(fraction: Float): Float = trackStart + trackWidth *
            if (isLtr) fraction else Theme.Size.FullFraction - fraction
        fun morphProgress(): Float = press.value.coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
        fun visualScaleX(): Float {
            val p = morphProgress()
            val baseX = restRatioX + (Theme.Size.FullFraction - restRatioX) * p
            return sliderScaleX(baseX * scaleX.value, velocity.value)
        }
        fun visualScaleY(): Float {
            val p = morphProgress()
            val baseY = restRatioY + (Theme.Size.FullFraction - restRatioY) * p
            return (baseY * scaleY.value *
                (Theme.Size.FullFraction - (velocity.value / Theme.SliderGlass.VelocityDivisor * Theme.SliderGlass.VelocitySquashY)
                    .coerceIn(-Theme.SliderGlass.MaxVelocityDistortion, Theme.SliderGlass.MaxVelocityDistortion)))
                .coerceIn(restRatioY * Theme.SliderGlass.MinScaleY, Theme.SliderGlass.PressedScale)
        }
        fun centerX(): Float {
            val half = thumbWidthPx * visualScaleX() * Theme.Size.CenterFraction
            return physicalX(animatedFraction.value).coerceIn(half, (widthPx - half).coerceAtLeast(half))
        }
        fun centerY(): Float {
            val half = thumbHeightPx * visualScaleY() * Theme.Size.CenterFraction
            return trackY.coerceIn(half, (heightPx - half).coerceAtLeast(half))
        }

        Canvas(Modifier.matchParentSize()) {
            val value = animatedFraction.value.coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
            val p = press.value.coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
            // 拖动时轨道平滑微膨胀（1.0× -> 1.55×），强化指尖触觉重量感。
            val activeTrackHeightPx = trackHeightPx * (1f + 0.55f * p)
            val start = physicalX(Theme.Size.EmptyFraction)
            val playedEnd = physicalX(value)
            val flowPhase = if (reducedMotion) 0f else (flowSeconds * 0.42f) % 1f
            drawLine(trackColor, Offset(trackStart, trackY), Offset(trackEnd, trackY), activeTrackHeightPx, StrokeCap.Round)
            drawLine(bufferColor, Offset(start, trackY), Offset(physicalX(bufferedFraction.coerceAtLeast(value)), trackY), activeTrackHeightPx, StrokeCap.Round)
            drawSkinnedPlayedTrack(resolvedSkin, start, playedEnd, trackY, activeTrackHeightPx, playedColor, p, flowPhase)
            if (!useAnimatedSkin && enabled) {
                conicLightPainter.draw(
                    scope = this,
                    fraction = value,
                    trackStart = trackStart,
                    trackEnd = trackEnd,
                    trackY = trackY,
                    trackHeightPx = activeTrackHeightPx,
                    accentColor = playedColor,
                    pressProgress = p,
                    isLtr = isLtr,
                    isDark = isDarkTrack,
                )
            }
            if (!trackMarkers.isEmpty) {
                trackMarkers.introEndFraction?.takeIf { it in 0.01f..0.99f }?.let { introFrac ->
                    val introX = physicalX(introFrac)
                    drawLine(
                        color = Color(0xFF4CE0B3).copy(alpha = 0.42f),
                        start = Offset(start, trackY),
                        end = Offset(introX, trackY),
                        strokeWidth = activeTrackHeightPx,
                        cap = StrokeCap.Round,
                    )
                    val tickHalf = (activeTrackHeightPx * 0.72f).coerceAtLeast(3.dp.toPx())
                    drawLine(
                        color = Color(0xFF7CF7D0),
                        start = Offset(introX, trackY - tickHalf),
                        end = Offset(introX, trackY + tickHalf),
                        strokeWidth = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
                trackMarkers.outroStartFraction?.takeIf { it in 0.01f..0.99f }?.let { outroFrac ->
                    val outroX = physicalX(outroFrac)
                    val endX = physicalX(Theme.Size.FullFraction)
                    drawLine(
                        color = Color(0xFFA78BFA).copy(alpha = 0.42f),
                        start = Offset(outroX, trackY),
                        end = Offset(endX, trackY),
                        strokeWidth = activeTrackHeightPx,
                        cap = StrokeCap.Round,
                    )
                    val tickHalf = (activeTrackHeightPx * 0.72f).coerceAtLeast(3.dp.toPx())
                    drawLine(
                        color = Color(0xFFC4B5FD),
                        start = Offset(outroX, trackY - tickHalf),
                        end = Offset(outroX, trackY + tickHalf),
                        strokeWidth = 2.dp.toPx(),
                        cap = StrokeCap.Round,
                    )
                }
                if (trackMarkers.bookmarkFractions.isNotEmpty()) {
                    val diamondRadius = (activeTrackHeightPx * 0.68f).coerceAtLeast(3.4.dp.toPx())
                    val bookmarkFill = Color(0xFFFFC567)
                    val bookmarkHalo = Color.Black.copy(alpha = 0.55f)
                    val diamond = Path()
                    trackMarkers.bookmarkFractions.forEach { marker ->
                        if (marker in 0.01f..0.99f) {
                            val mx = physicalX(marker)
                            diamond.reset()
                            diamond.moveTo(mx, trackY - diamondRadius)
                            diamond.lineTo(mx + diamondRadius, trackY)
                            diamond.lineTo(mx, trackY + diamondRadius)
                            diamond.lineTo(mx - diamondRadius, trackY)
                            diamond.close()
                            drawPath(diamond, bookmarkFill)
                            drawPath(diamond, bookmarkHalo, style = Stroke(width = 1.dp.toPx()))
                        }
                    }
                }
            } else if (markerFractions.isNotEmpty()) {
                val markerColor = Color.White.copy(alpha = .78f)
                val markerRadius = (activeTrackHeightPx * .55f).coerceAtLeast(2f)
                markerFractions.forEach { marker ->
                    if (marker in 0.01f..0.99f) {
                        drawCircle(markerColor, radius = markerRadius, center = Offset(physicalX(marker), trackY))
                    }
                }
            }
            if (runFlow && !reducedMotion && enabled) {
                val baseRadius = minOf(10.5.dp.toPx(), widthPx * 0.12f)
                val flowThumbX = playedEnd.coerceIn(baseRadius * 1.4f, (widthPx - baseRadius * 1.4f).coerceAtLeast(baseRadius * 1.4f))
                drawSliderFlowParticles(resolvedSkin, start, playedEnd, trackY, flowThumbX, flowSeconds, playedColor)
            }
            if (useAnimatedSkin) {
                val baseThumbRadius = minOf(10.5.dp.toPx(), widthPx * 0.12f)
                val clampedThumbX = playedEnd.coerceIn(baseThumbRadius * 1.4f, (widthPx - baseThumbRadius * 1.4f).coerceAtLeast(baseThumbRadius * 1.4f))
                val nowNanos = trailState.frameNanos
                if (tracking && !reducedMotion && nowNanos > 0L) {
                    trailState.emitIfMoved(clampedThumbX, trackY, velocity.value, nowNanos)
                }
                if (!reducedMotion && nowNanos > 0L) {
                    trailState.draw(this, resolvedSkin, nowNanos)
                }
                drawAnimatedSliderThumb(
                    skin = resolvedSkin,
                    center = Offset(clampedThumbX, trackY),
                    baseRadius = baseThumbRadius,
                    fraction = value,
                    pressProgress = p,
                    velocity = velocity.value,
                    reducedMotion = reducedMotion,
                    sprite = thumbSprite,
                )
            }
        }

        if (showTimeBubble && enabled) {
            val reduced = LocalReducedMotion.current
            val previewMillis = (duration.toDouble() * previewFraction).roundToLong().coerceIn(Playback.Start, duration)
            val deltaSec = (previewMillis - dragStartPosition) / Playback.MillisPerSecond
            val deltaText = when {
                deltaSec > 0L -> "+${formatTime(deltaSec * Playback.MillisPerSecond)}"
                deltaSec < 0L -> "-${formatTime(-deltaSec * Playback.MillisPerSecond)}"
                else -> null
            }
            val bubbleShape = RoundedCornerShape(Theme.Radius.Pill)
            var measuredBubbleWidth by remember { mutableIntStateOf(0) }
            val fallbackBubbleWidthPx = with(density) { (if (deltaText != null) 124.dp else 72.dp).toPx() }
            val bubbleYOffsetPx = with(density) { (if (useAnimatedSkin) -44 else -38).dp.toPx() }
            AnimatedVisibility(
                visible = tracking,
                modifier = Modifier
                    .onSizeChanged { measuredBubbleWidth = it.width }
                    .graphicsLayer {
                        val halfBubble = (if (measuredBubbleWidth > 0) measuredBubbleWidth.toFloat() else fallbackBubbleWidthPx) * 0.5f
                        val clampedCenter = physicalX(previewFraction).coerceIn(halfBubble, (widthPx - halfBubble).coerceAtLeast(halfBubble))
                        translationX = clampedCenter - halfBubble
                        translationY = trackY + bubbleYOffsetPx
                    },
                enter = ColorOs17Motion.popupEnter(
                    reduced = reduced,
                    initialScale = 0.88f,
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f),
                ),
                exit = ColorOs17Motion.popupExit(
                    reduced = reduced,
                    targetScale = 0.90f,
                    transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f),
                ),
            ) {
                Row(
                    Modifier.clip(bubbleShape)
                        .background(Color(0xD8111621))
                        .border(Theme.Space.Hairline, Color.White.copy(alpha = 0.28f), bubbleShape)
                        .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Tiny),
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppText(formatTime(previewMillis), style = Theme.Type.NumericLabel, color = Theme.Colors.OnMedia, maxLines = 1)
                    if (deltaText != null) {
                        AppText(deltaText, style = Theme.Type.NumericMicro, color = Theme.Colors.Accent, maxLines = 1)
                    }
                    scrubPrecision.label?.let { precisionLabel ->
                        AppText(precisionLabel, style = Theme.Type.Micro, color = Color(0xFFFFC567), maxLines = 1)
                    }
                }
            }
        }

        if (!useAnimatedSkin) {
            val isDarkThumb = Theme.isDark
            val lightDir = LocalGlassLight.current
            GlassSurface(
                modifier = Modifier.size(with(density) { thumbWidthPx.toDp() }, with(density) { thumbHeightPx.toDp() })
                    .graphicsLayer {
                        this.scaleX = visualScaleX()
                        this.scaleY = visualScaleY()
                        translationX = centerX() - thumbWidthPx * Theme.Size.CenterFraction
                        translationY = centerY() - thumbHeightPx * Theme.Size.CenterFraction
                    },
                shape = RoundedCornerShape(Theme.Radius.Pill),
                tint = Color.Transparent,
                lightResponse = false,
                style = CatalogGlassStyle.SLIDER_THUMB,
                materialProgress = press.value.coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction),
                shadow = {
                    LiquidGlassShadow(
                        radius = 4.dp,
                        offset = DpOffset(0.dp, 1.5.dp),
                        color = Color.Black.copy(alpha = if (isDarkThumb) 0.28f else 0.11f),
                    )
                },
                innerShadow = {
                    val p = press.value.coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                    if (p > 0.01f) {
                        LiquidGlassInnerShadow(
                            radius = 4.dp * p,
                            offset = DpOffset(0.dp, 2.dp * p),
                            color = Color.Black.copy(alpha = 0.20f),
                            alpha = p,
                        )
                    } else null
                },
                highlight = {
                    val p = press.value.coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                    if (p > 0.01f) {
                        LiquidGlassHighlight(
                            width = 0.5.dp,
                            blurRadius = 0.25.dp,
                            alpha = p * 0.85f,
                            mode = LiquidGlassHighlightMode.AMBIENT,
                            falloff = 1.65f,
                            darkWeight = 0.65f,
                            lightDirection = lightDir.value,
                        )
                    } else null
                },
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    val p = press.value.coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                    val sx = visualScaleX()
                    val sy = visualScaleY()
                    val cx = centerX()
                    val cy = centerY()
                    val value = animatedFraction.value.coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                    fun localPoint(fraction: Float) = Offset(
                        (physicalX(fraction) - cx) / sx + size.width * Theme.Size.CenterFraction,
                        (trackY - cy) / sy + size.height * Theme.Size.CenterFraction,
                    )
                    // 适配上游 trackBackdrop：真实 GPU 背景上叠加细轨道投影，不复刻视频帧。
                    val projectionX = Theme.SliderGlass.TrackProjectionRestScaleX +
                        (Theme.Size.FullFraction - Theme.SliderGlass.TrackProjectionRestScaleX) * p
                    scale(projectionX, p) {
                        drawLine(trackColor.copy(alpha = trackColor.alpha * p), localPoint(Theme.Size.EmptyFraction), localPoint(Theme.Size.FullFraction), trackHeightPx / sy, StrokeCap.Round)
                        drawLine(bufferColor.copy(alpha = bufferColor.alpha * p), localPoint(Theme.Size.EmptyFraction), localPoint(bufferedFraction.coerceAtLeast(value)), trackHeightPx / sy, StrokeCap.Round)
                        drawLine(playedColor.copy(alpha = playedColor.alpha * p), localPoint(Theme.Size.EmptyFraction), localPoint(value), trackHeightPx / sy, StrokeCap.Round)
                    }
                    // Catalog 松手时纯白胶囊，按住后逐渐暴露真实背景、色散与蓝色轨道。
                    drawRect(Color.White.copy(alpha = Theme.Size.FullFraction - p))
                }
            }
        }
    }
}

private fun sliderFraction(position: Long, duration: Long): Float = if (duration > Playback.Start) {
    (position.toDouble() / duration).toFloat().coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
} else Theme.Size.EmptyFraction

private fun sliderScaleX(scale: Float, velocity: Float): Float = (scale /
    (Theme.Size.FullFraction - (velocity / Theme.SliderGlass.VelocityDivisor * Theme.SliderGlass.VelocityStretchX)
        .coerceIn(-Theme.SliderGlass.MaxVelocityDistortion, Theme.SliderGlass.MaxVelocityDistortion)))
    .coerceIn(Theme.SliderGlass.MinScaleY,
        Theme.SliderGlass.PressedScale / (Theme.Size.FullFraction - Theme.SliderGlass.MaxVelocityDistortion))

