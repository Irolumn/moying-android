/*
 * Copyright 2025 Kyant
 * Licensed under the Apache License, Version 2.0.
 * http://www.apache.org/licenses/LICENSE-2.0
 * Distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND.
 * See app/src/main/assets/licenses/Kyant-Backdrop-Apache-2.0.txt for full terms.
 *
 * Modified 2026-11-02 for Moying. Adapted GPU backdrop projection and
 * velocity/press-driven lens animation from Kyant0/AndroidLiquidGlass,
 * commit 65ab177e90e5c1d8c62e70cf7755841982da65f6, LayerBackdrop.kt,
 * DrawBackdropModifier.kt and catalog/components/LiquidBottomTabs.kt.
 * Added bounded scroll tethering and continuous swipe selection; foreground
 * remains separate and the backdrop projection compensates layer transforms.
 */
package com.moying.app

import android.os.Build
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.tanh
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val PressExpansionYRatio = .25f
private const val LensTouchFollow = .08f

/** The pointer updates the glass directly. Only the return to rest needs an animation. */
private class NavigationGlassPull {
    var offset by mutableStateOf(Offset.Zero)
    private var returnJob: Job? = null

    fun stopReturning() {
        returnJob?.cancel()
        returnJob = null
    }

    fun settle(scope: CoroutineScope) {
        stopReturning()
        returnJob = scope.launch {
            Animatable(offset, Offset.VectorConverter).animateTo(
                Offset.Zero, spring(Theme.NavGlass.TetherDamping, Theme.NavGlass.TetherStiffness),
            ) { offset = value }
        }
    }
}

/** 输入：选中项、滚动牵引和提交回调；输出：跟手滑动、弹性吸附及保持世界坐标的玻璃导航。 */
@Composable
fun NavLiquidGlass(
    selectedIndex: Int,
    itemCount: Int,
    modifier: Modifier = Modifier,
    scrollState: ScrollNavigationState? = null,
    onSelected: (Int) -> Unit = {},
    linkedPosition: State<Float>? = null,
    onPagerDragStart: () -> Unit = {},
    onPagerDragPosition: (Float) -> Unit = {},
    onPagerDragEnd: (Int, Float) -> Unit = { _, _ -> },
    onPagerDragCancel: () -> Unit = {},
    glassEnabled: Boolean = true,
    usePageBackdrop: Boolean = true,
    content: @Composable BoxScope.(State<Float>) -> Unit,
) {
    val tuningState = LocalGlassTuning.current
    val features = LocalGlassFeatures.current
    val samplingScale = remember(tuningState) {
        derivedStateOf { glassSampleScale(catalogBlurRadius(CatalogGlassStyle.BOTTOM_TABS, 0f, tuningState.value)) }
    }
    val light = LocalGlassLight.current
    val lowPowerNav = LocalGlassPerformanceMode.current
    val printed = usePageBackdrop && (Theme.stylePack.usesPrintNavigation)
    val dockCornerDp = if (usePageBackdrop) Theme.Radius.Dock else Theme.Radius.Pill
    val backdrop = if (glassEnabled && usePageBackdrop) LocalPageBackdrop.current else null
    val ambient = if (glassEnabled) LocalAmbientBackdrop.current else null
    val feedback = LocalInteractionHaptics.current
    val density = LocalDensity.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    // Keep the compiled material and its last uniform snapshot across switch changes.
    val reading = if (usePageBackdrop && itemCount == 2) DockReading.TABS else DockReading.NONE
    val material by remember(density.density, Theme.isDark, reading) {
        lazy(LazyThreadSafetyMode.NONE) { createNavigationGlassEffect(density.density, CatalogGlassStyle.BOTTOM_TABS, reading) }
    }
    val blurredMaterial by remember(density.density, Theme.isDark, reading) {
        lazy(LazyThreadSafetyMode.NONE) { createNavigationGlassEffect(density.density * .5f, CatalogGlassStyle.BOTTOM_TABS, reading) }
    }
    val glassLayer = rememberGraphicsLayer()
    val animationScope = rememberCoroutineScope()
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy()) }
    val touchInteraction = rememberGlassTouchInteraction(enabled = windowFocused)
    var dragging by remember { mutableStateOf(false) }
    var navigationWidth by remember { mutableFloatStateOf(1f) }
    var releaseSequence by remember { mutableIntStateOf(0) }
    var releasePosition by remember { mutableStateOf<Float?>(null) }
    var releaseVelocity by remember { mutableStateOf<Float?>(null) }
    val selection = remember { Animatable(selectedIndex.toFloat()) }
    val lift = remember { Animatable(0f) }
    val pull = remember { NavigationGlassPull() }
    val latestSelected by rememberUpdatedState(selectedIndex)
    val latestOnSelected by rememberUpdatedState(onSelected)
    val latestLinkedPosition by rememberUpdatedState(linkedPosition)
    val latestOnDragStart by rememberUpdatedState(onPagerDragStart)
    val latestOnDragPosition by rememberUpdatedState(onPagerDragPosition)
    val latestOnDragEnd by rememberUpdatedState(onPagerDragEnd)
    val latestOnDragCancel by rememberUpdatedState(onPagerDragCancel)
    val reducedMotion = LocalReducedMotion.current
    val selectionPosition = remember {
        derivedStateOf {
            // 拖动时 1:1 紧跟手指与页面；点击切页与松手后交由独立欠阻尼弹簧完成，不被 Pager 边界锁死，呈现真实过冲 Q 弹。
            val linked = latestLinkedPosition?.value
            if (dragging && linked != null) linked else releasePosition ?: selection.value
        }
    }
    val lensPosition = remember {
        derivedStateOf { selectionPosition.value + if (dragging && latestLinkedPosition != null) pull.offset.y else 0f }
    }
    val spot = remember { LiquidTouchSpotlight() }
    val strain = rememberDockStrain(lensPosition, enabled = !reducedMotion && windowFocused)
    LaunchedEffect(selectedIndex, dragging, releaseSequence, reducedMotion) {
        if (dragging) return@LaunchedEffect
        val velocity = releaseVelocity ?: selection.velocity
        val from = releasePosition
        // Keep the release sample visible until the spring has taken it, even on a same-frame flick.
        if (reducedMotion) selection.snapTo(selectedIndex.toFloat())
        else if (from != null) selection.snapTo(from)
        releaseVelocity = null
        releasePosition = null
        if (!reducedMotion) {
            selection.animateTo(
                selectedIndex.toFloat(), spring(Theme.NavGlass.SelectionDamping, Theme.NavGlass.SelectionStiffness),
                initialVelocity = velocity,
            )
        }
    }
    // A short tap still lifts completely. Navigation commits independently and can retarget mid-flight.
    LaunchedEffect(touchInteraction.contactSequence, selectedIndex, reducedMotion, windowFocused) {
        if (!windowFocused || reducedMotion) {
            lift.snapTo(0f)
            return@LaunchedEffect
        }
        if (touchInteraction.touch == null && abs(selection.value - selectedIndex) < .01f) return@LaunchedEffect
        lift.animateTo(1f, spring(.84f, 620f, .012f))
        snapshotFlow { !touchInteraction.pressed && !dragging && abs(lensPosition.value - latestSelected) < .05f }
            .first { it }
        lift.animateTo(0f, spring(.86f, 435f))
    }

    // Use exactly the same local rectangle for the page shader and the separate foreground layer.
    fun Density.lensBounds(size: Size): Rect {
        val inset = Theme.NavGlass.CapsuleInset.toPx()
        val cell = ((size.width - inset * 2f) / itemCount.coerceAtLeast(1)).coerceAtLeast(1f)
        val pressure = lift.value.coerceIn(0f, 1f)
        val stretch = strain.value
        val scale = 1f + pressure * .105f
        val w = (cell - Theme.NavGlass.CapsuleGap.toPx() * 2f) * scale * (1f + stretch)
        val h = (size.height - inset * 2f) * (1f + .19f * pressure) * (1f - stretch * .8f)
        val position = lensPosition.value
        val bounded = position.coerceIn(0f, (itemCount - 1).coerceAtLeast(0).toFloat())
        val center = inset + (bounded + .5f + .32f * tanh((position - bounded) * 2.2f)) * cell
        val follow = tanh(((touchInteraction.touch?.x ?: center) - center) / cell) * cell * LensTouchFollow *
            touchInteraction.pressProgress.coerceIn(0f, 1f)
        return Rect(center + follow - w / 2f, (size.height - h) / 2f, center + follow + w / 2f, (size.height + h) / 2f)
    }
    LaunchedEffect(scrollState, feedback) {
        if (scrollState != null) snapshotFlow { scrollState.boundaryEvent }.drop(1).collect { feedback.boundary() }
    }

    Box(modifier.graphicsLayer {
        val vertical = abs(scrollState?.pullFraction ?: 0f)
        val horizontalLimit = Theme.NavGlass.HorizontalTether.toPx()
        val horizontal = (pull.offset.x / horizontalLimit.coerceAtLeast(1f)).coerceIn(-1f, 1f)
        val lastIdx = (itemCount - 1).coerceAtLeast(0).toFloat()
        // 胶囊到达首尾页签时给整条底栏极轻柔的惯性微推（最大 ~6dp），克制高级不晃眼。
        val edgeOvershoot = if (reducedMotion) 0f else (selection.value - selection.value.coerceIn(0f, lastIdx))
        val edgeRecoilX = edgeOvershoot * 7.dp.toPx()
        val edgeSquash = abs(edgeOvershoot).coerceAtMost(0.20f)
        val pressure = if (reducedMotion) 0f else maxOf(touchInteraction.pressProgress, lift.value * .45f).coerceIn(0f, Theme.NavGlass.MaxPress)
        val expansion = Theme.BottomTabsGlass.PressExpansion.toPx() * pressure
        val pressScaleX = 1f + expansion / size.width.coerceAtLeast(1f)
        val pressScaleY = 1f + expansion * PressExpansionYRatio / size.height.coerceAtLeast(1f)
        scaleX = pressScaleX * (1f - vertical * Theme.NavGlass.TetherScaleX + abs(horizontal) * Theme.NavGlass.TetherScaleX + edgeSquash * 0.05f)
        scaleY = pressScaleY * (1f + vertical * Theme.NavGlass.TetherScaleY - abs(horizontal) * Theme.NavGlass.TetherScaleY - edgeSquash * 0.04f)
        // 外边距内保留最大牵引，永远不会被拉到屏幕外或盖住系统手势区。
        val availableX = (Theme.BottomTabsGlass.SideInset.toPx() - size.width * Theme.NavGlass.TetherScaleX / 2f - Theme.Space.Hairline.toPx()).coerceAtLeast(0f)
        val nudgeX = if (reducedMotion) 0f else horizontalLimit * 0.45f * tanh(0.06f * touchInteraction.dragOffset.x / horizontalLimit.coerceAtLeast(1f))
        translationX = (pull.offset.x + nudgeX + edgeRecoilX).coerceIn(-availableX, availableX)
        translationY = scrollState?.offsetY ?: 0f
    }.observeGlassTouch(touchInteraction).pointerInput(itemCount, density.density, windowFocused) {
        if (!windowFocused) return@pointerInput
        var startPosition = 0f
        var startIndex = 0
        var distance = 0f
        var lastBounded = 0f
        var lastDetent = 0
        var boundarySent = false
        val velocityTracker = VelocityTracker()
        val horizontalLimit = with(density) { Theme.NavGlass.HorizontalTether.toPx() }
        val inset = with(density) { Theme.NavGlass.CapsuleInset.toPx() }
        fun tabWidth() = ((navigationWidth - inset * 2f) / itemCount.coerceAtLeast(1)).coerceAtLeast(1f)
        var dragInProgress = false
        fun cancelDrag() {
            if (!dragInProgress) return
            dragInProgress = false
            releasePosition = lensPosition.value
            releaseVelocity = 0f
            releaseSequence++
            dragging = false
            pull.stopReturning()
            pull.offset = Offset.Zero
            touchInteraction.reset()
            latestOnDragCancel()
        }
        try {
            detectHorizontalDragGestures(
                onDragStart = { point ->
                    dragInProgress = true
                    latestOnDragStart()
                    startPosition = selectionPosition.value
                    startIndex = startPosition.roundToInt().coerceIn(0, (itemCount - 1).coerceAtLeast(0))
                    distance = 0f
                    lastBounded = startPosition
                    velocityTracker.resetTracking()
                    velocityTracker.addPosition(SystemClock.uptimeMillis(), Offset.Zero)
                    lastDetent = startIndex
                    boundarySent = false
                    dragging = true
                    pull.stopReturning()
                    touchInteraction.moveTouch(point)
                    feedback.tap()
                    if (latestLinkedPosition == null) {
                        animationScope.launch(start = CoroutineStart.UNDISPATCHED) { selection.stop() }
                    }
                },
                onDragEnd = {
                    val lastIndex = (itemCount - 1).coerceAtLeast(0)
                    velocityTracker.addPosition(SystemClock.uptimeMillis(), Offset(distance, 0f))
                    val velocity = (velocityTracker.calculateVelocity().x / tabWidth())
                        .coerceIn(-Theme.NavGlass.MaxSwipeVelocity, Theme.NavGlass.MaxSwipeVelocity)
                    val target = (lastBounded + velocity * Theme.BottomTabsGlass.FlingProjectionSeconds)
                        .roundToInt().coerceIn(0, lastIndex)
                    releasePosition = lensPosition.value
                    releaseVelocity = velocity
                    releaseSequence++
                    dragInProgress = false
                    dragging = false
                    pull.settle(animationScope)
                    if (target != startIndex) feedback.confirm()
                    latestOnDragEnd(target, velocity)
                    if (latestLinkedPosition == null && target != latestSelected) latestOnSelected(target)
                },
                onDragCancel = ::cancelDrag,
            ) { change, amount ->
                change.consume() // 超过系统横向 slop 后取消子项点击；单击和无障碍仍交给 clickable。
                touchInteraction.moveTouch(change.position)
                distance += amount
                val cell = tabWidth()
                val raw = startPosition + distance / cell
                val lastIndex = (itemCount - 1).coerceAtLeast(0).toFloat()
                val bounded = raw.coerceIn(0f, lastIndex)
                lastBounded = bounded
                val overshoot = raw - bounded
                val resisted = bounded + Theme.NavGlass.SwipeRubber * tanh(overshoot)
                velocityTracker.addPosition(change.uptimeMillis, Offset(distance, 0f))
                // A bounded rubber pull inspired by OShin's LiquidButton.
                pull.offset = Offset(horizontalLimit * tanh(distance / cell), resisted - bounded)
                // Pager 接收每次 move；橡皮筋仅施加给边界外的透镜，不制造第二套页码动画。
                latestOnDragPosition(bounded)
                if (latestLinkedPosition == null) {
                    animationScope.launch(start = CoroutineStart.UNDISPATCHED) { selection.snapTo(resisted) }
                }
                val detent = bounded.roundToInt()
                if (detent != lastDetent) { feedback.detent(); lastDetent = detent }
                if (raw !in 0f..lastIndex && !boundarySent) { feedback.boundary(); boundarySent = true }
            }
        } finally {
            // Window loss or pointer modifier replacement can cancel the detector itself.
            cancelDrag()
        }
    }.onGloballyPositioned {
        coordinates = it
        navigationWidth = it.size.width.toFloat()
    }) {
      Box(Modifier.matchParentSize().drawWithCache {
        val sampleRatio = samplingScale.value
        val padding = ceil(Theme.NavGlass.SamplePadding.toPx())
        val layerSize = IntSize(
            ceil((size.width + padding * 2f) * sampleRatio).toInt(),
            ceil((size.height + padding * 2f) * sampleRatio).toInt(),
        )
        val stroke = Theme.NavGlass.CapsuleStroke.toPx()
        val outerStroke = Theme.NavGlass.OuterStroke.toPx()
        val radius = dockCornerDp.toPx().coerceAtMost(size.height / 2f)
        val isPillDock = radius >= size.height * 0.49f
        val radii = if (isPillDock) null else floatArrayOf(radius, radius, radius, radius)
        val outline = androidx.compose.ui.graphics.Outline.Rounded(
            androidx.compose.ui.geometry.RoundRect(Rect(Offset.Zero, size), CornerRadius(radius)))
        val outerRim = Brush.verticalGradient(listOf(Theme.NavGlass.TopRim, Theme.NavGlass.QuietRim, Theme.NavGlass.BottomRim))
        val drawFallbackInk = dockFallback(reading)
        var recordedLayer: GraphicsLayer? = null
        var recordedOffset = Offset.Unspecified
        var recordedScale = Size.Unspecified
        onDrawBehind {
            val progress = lift.value.coerceIn(0f, 1f)
            val capsule = lensBounds(size)
            val lensHeight = capsule.height
            val capsuleCorner = resolveDockCapsuleCornerPx(
                dockRadiusPx = radius,
                dockHeightPx = size.height,
                insetPx = Theme.NavGlass.CapsuleInset.toPx(),
                capsuleHeightPx = lensHeight,
                minCornerPx = 2.dp.toPx(),
            )
            val contact = touchInteraction.touch ?: capsule.center
            val placed = coordinates?.takeIf { it.isAttached }
            // Keep the same backdrop through a drag so the glass does not change tint.
            val usePage = backdrop?.enabled == true && backdrop.ready
            // The persistent pageLayer is a live display-list dependency. Its
            // children update without a per-frame observable invalidation loop.
            val inputLayer = if (usePage) backdrop?.pageLayer else ambient?.takeIf { it.ready }?.layer
            val inputBounds = if (usePage) backdrop?.hostBounds else ambient?.bounds
            val effect = if (inputLayer != null && inputBounds != null && placed != null) {
                if (sampleRatio == 1f) material else blurredMaterial
            } else null
            val tuning = tuningState.value
            if (effect == null) {
                val fill = if (glassEnabled) Theme.NavGlass.FallbackFill.copy(alpha = tuning.translucentOpacity)
                    else Theme.NavGlass.FallbackFill
                drawRoundRect(fill, cornerRadius = CornerRadius(radius))
                drawFallbackInk()
            }
            if (effect != null && inputLayer != null && inputBounds != null && placed != null) {
                val origin = placed.localToRoot(Offset.Zero)
                val endX = placed.localToRoot(Offset(size.width, 0f))
                val endY = placed.localToRoot(Offset(0f, size.height))
                val sx = ((endX.x - origin.x) / size.width.coerceAtLeast(1f)).coerceAtLeast(.01f)
                val sy = ((endY.y - origin.y) / size.height.coerceAtLeast(1f)).coerceAtLeast(.01f)
                // The moving lens is part of the shell's coordinate mapping, so
                // both read the page through a single blur and shader pass.
                val sampleCapsule = Rect(capsule.topLeft * sampleRatio, capsule.bottomRight * sampleRatio)
                val sampleRadii = radii?.let { arr ->
                    if (sampleRatio == 1f) arr else FloatArray(4) { arr[it] * sampleRatio }
                }
                val navLight = if (!lowPowerNav && tuning.highlight > 0f) quantizeGlassLight(light.value)
                    else Offset(Theme.NavGlass.LightX, Theme.NavGlass.LightY)
                val sampleCapsuleCorner = if (isPillDock) null else capsuleCorner * sampleRatio
                effect.update(size * sampleRatio, padding * sampleRatio, sampleCapsule, contact * sampleRatio, progress,
                    cornerRadii = sampleRadii,
                    surfaceTint = Theme.NavGlass.Tint, releaseProgress = touchInteraction.releaseProgress,
                    tuning = tuning,
                    lightDirection = navLight,
                    capsuleCornerRadius = sampleCapsuleCorner)
                val renderEffect = effect.effect
                if (glassLayer.renderEffect !== renderEffect) glassLayer.renderEffect = renderEffect
                val sampleOffset = Offset(padding + (inputBounds.left - origin.x) / sx,
                    padding + (inputBounds.top - origin.y) / sy) * sampleRatio
                val sampleScale = Size(sampleRatio / sx, sampleRatio / sy)
                if (recordedLayer !== inputLayer || recordedOffset != sampleOffset || recordedScale != sampleScale) {
                    glassLayer.record(size = layerSize) {
                        // Cull page draws outside the navigation viewport and its sampling margin.
                        clipRect(0f, 0f, layerSize.width.toFloat(), layerSize.height.toFloat()) {
                            translate(sampleOffset.x, sampleOffset.y) {
                                scale(sampleScale.width, sampleScale.height, pivot = Offset.Zero) { drawLayer(inputLayer) }
                            }
                        }
                    }
                    recordedLayer = inputLayer
                    recordedOffset = sampleOffset
                    recordedScale = sampleScale
                }
                translate(-padding, -padding) {
                    scale(1f / sampleRatio, 1f / sampleRatio, pivot = Offset.Zero) { drawLayer(glassLayer) }
                }
            }
            if (usePageBackdrop) {
                drawRoundRect(Theme.NavGlass.ReadingVeil, cornerRadius = CornerRadius(radius))
            }
            val fillFade = if (effect == null) .25f else 1f
            if (printed) {
                // 纸媒/周刊主题：在真实液态玻璃折射基础上保留标志性朱红透色选中框与微细纸墨边界。
                drawRoundRect(
                    Theme.Colors.Accent.copy(alpha = (if (Theme.isDark) .24f else .15f) * (1f - progress * 0.45f)),
                    capsule.topLeft, capsule.size, CornerRadius(capsuleCorner),
                )
                drawRoundRect(
                    Theme.Colors.Accent.copy(alpha = if (Theme.isDark) .48f else .38f),
                    capsule.topLeft, capsule.size, CornerRadius(capsuleCorner),
                    style = Stroke(1.dp.toPx()),
                )
                drawRoundRect(
                    Theme.Colors.Border.copy(alpha = if (Theme.isDark) .38f else .46f),
                    Offset(outerStroke / 2f, outerStroke / 2f),
                    Size(size.width - outerStroke, size.height - outerStroke),
                    CornerRadius(radius),
                    style = Stroke(1.dp.toPx()),
                )
            } else {
                val tint = if (usePageBackdrop) Theme.Colors.Accent else Theme.Colors.Text
                drawRoundRect(tint.copy(alpha = Theme.NavGlass.CapsuleTintAlpha * (1f - progress * fillFade)),
                    capsule.topLeft, capsule.size, CornerRadius(capsuleCorner))
            }
            if (glassEnabled && features.spreadingLight && !reducedMotion) {
                spot.draw(this, outline, touchInteraction.pressProgress, contact, Theme.isDark,
                    touchInteraction.releaseProgress, tuning.highlight * 1.5f)
            }
            // 不因切页首帧临时补亮边，继续保留 1.7.3 的闪白修复。
            if (effect == null && (!glassEnabled || inputLayer != null || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU)) {
                drawRoundRect(Theme.NavGlass.CapsuleRim, capsule.topLeft, capsule.size,
                    CornerRadius(capsuleCorner), style = Stroke(stroke))
                drawRoundRect(outerRim, Offset(outerStroke / 2f, outerStroke / 2f),
                    Size(size.width - outerStroke, size.height - outerStroke), CornerRadius(radius),
                    alpha = if (glassEnabled) (tuning.highlight * 2f).coerceAtMost(1f) else 1f,
                    style = Stroke(outerStroke))
            }
        }
      })
      Box(Modifier.fillMaxSize().zIndex(Theme.NavGlass.ForegroundZ).dockContentLens(
          enabled = glassEnabled && features.textLens && !reducedMotion,
          amount = { lift.value * (tuningState.value.refraction / GlassTuning.Default.refraction) },
          bounds = { lensBounds(it) },
          cornerRadius = { dockSize, rect ->
              resolveDockCapsuleCornerPx(
                  dockRadiusPx = dockCornerDp.toPx().coerceAtMost(dockSize.height / 2f),
                  dockHeightPx = dockSize.height,
                  insetPx = Theme.NavGlass.CapsuleInset.toPx(),
                  capsuleHeightPx = rect.height,
                  minCornerPx = 2.dp.toPx(),
              )
          },
      )) {
          content(selectionPosition)
      }
    }
}
