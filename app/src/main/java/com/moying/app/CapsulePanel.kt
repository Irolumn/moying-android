package com.moying.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class HomePanel(val title: String) {
    SOURCES("片源与导入"), SEARCH("搜索影片"), APPEARANCE("设置"),
}

/** 底部设置面板顶部标题栏专用的下拉收起修饰符，避免正文滚动/滑块拖动误触关闭。 */
internal val LocalSheetHeaderDrag = compositionLocalOf<Modifier> { Modifier }

@Stable
internal class CapsulePanelState(initial: HomePanel? = null) {
    var active by mutableStateOf(initial)
        private set
    var presented by mutableStateOf(initial)
        internal set
    internal var frame by mutableStateOf(if (initial == null) CapsuleFrame.Closed else CapsuleFrame.Open)
    internal val anchors = mutableStateMapOf<HomePanel, Rect>()
    internal val compactAnchors = mutableStateMapOf<HomePanel, Rect>()
    internal var origin by mutableStateOf<Rect?>(null)
        private set
    internal var compact by mutableStateOf(false)
        private set

    fun open(panel: HomePanel) = show(panel, false)
    fun openCompact(panel: HomePanel) = show(panel, true)

    private fun show(panel: HomePanel, fromCompact: Boolean) {
        if (presented != panel) frame = CapsuleFrame.Closed
        // Freeze before the header gives up the button. Its live bounds change during that movement.
        origin = (if (fromCompact) compactAnchors else anchors)[panel]
        compact = fromCompact
        presented = panel
        active = panel
    }
    fun dismiss() { active = null }

    companion object {
        val StateSaver = Saver<CapsulePanelState, String>(
            save = { it.active?.name.orEmpty() },
            restore = { saved -> CapsulePanelState(HomePanel.entries.find { it.name == saved }) },
        )
    }
}

@Composable
internal fun rememberCapsulePanelState() = rememberSaveable(saver = CapsulePanelState.StateSaver) { CapsulePanelState() }

/** Record the real capsule, keeping its layout slot while the travelling glass replaces it. */
internal fun Modifier.capsuleAnchor(state: CapsulePanelState, panel: HomePanel): Modifier =
    onGloballyPositioned { state.anchors[panel] = it.boundsInRoot() }
        .graphicsLayer { alpha = if (state.presented == panel) 0f else 1f }

internal fun Modifier.searchNeighbors(state: CapsulePanelState, actions: Boolean = false): Modifier =
    graphicsLayer {
        if (state.presented == HomePanel.SEARCH) {
            val frame = state.frame
            alpha = frame.neighbors
            scaleX = 1f + if (actions) .055f * frame.swell - .11f * frame.slot else 0f
            scaleY = 1f + if (actions) .065f * frame.swell else 0f
            if (actions) transformOrigin = TransformOrigin(1f, .5f)
        } else if (state.compact && state.presented == HomePanel.SOURCES) {
            alpha = 1f - state.frame.growth.coerceIn(0f, 1f)
        }
    }

/** 首页顶栏与片源面板开合共用同一套胶囊内容，避免打开或关闭时在「片源」与实际片源名之间闪烁跳跃。 */
@Composable
internal fun SourceCapsuleLabel(
    name: String,
    modifier: Modifier = Modifier,
    statusColor: Color? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier.height(Theme.Size.Touch).widthIn(max = 140.dp)
            .then(if (onClick != null) Modifier.hapticClickable(onClick = onClick) else Modifier)
            .padding(horizontal = Theme.Space.Medium),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
    ) {
        if (statusColor != null) {
            Box(
                Modifier.size(6.dp)
                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                    .background(statusColor),
            )
        }
        AppText(
            name,
            style = Theme.Type.Label,
            color = Theme.Colors.Text,
            maxLines = 1,
            modifier = Modifier.weight(1f, fill = false),
        )
        AppIcon(Theme.IconPaths.ChevronDown, Modifier.size(14.dp), tint = Theme.Colors.Secondary)
    }
}

/**
 * A single glass surface changes bounds from the capsule to the measured panel.
 * Text is measured once at the final width and clipped, never stretched. Everything
 * shares the Activity root so the background stays aligned through the transition.
 */
@Composable
internal fun CapsulePanelHost(
    state: CapsulePanelState,
    savedPanels: SaveableStateHolder,
    onDismiss: () -> Unit,
    sourceLabel: String = "片源",
    sourceStatusColor: Color? = null,
    content: @Composable (HomePanel, Boolean) -> Unit,
) {
    val reducedMotion = LocalReducedMotion.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { 150.dp.toPx() }
    val flickMinDistancePx = with(density) { 56.dp.toPx() }
    val flickVelocityThresholdPx = with(density) { 950.dp.toPx() }
    val dismissFadeRangePx = with(density) { 280.dp.toPx() }
    val sheetDragOffset = remember { Animatable(0f) }
    var rawDragOffset by remember { mutableFloatStateOf(0f) }
    // 持久化宿主坐标系原点，并用状态栏+外边距做首帧精确兜底，彻底消灭展开第 1 帧按钮向下跳位的错觉。
    var measuredContainerOrigin by remember { mutableStateOf<Offset?>(null) }
    val statusTopPx = WindowInsets.statusBars.getTop(density).toFloat()
    val fallbackContainerOrigin = Offset(
        with(density) { Theme.Space.Medium.toPx() },
        statusTopPx + with(density) { Theme.Space.Small.toPx() },
    )
    val containerOrigin = measuredContainerOrigin ?: fallbackContainerOrigin
    LaunchedEffect(state.active, reducedMotion) {
        val opening = state.active != null
        val destination = if (opening) CapsuleFrame.Open else CapsuleFrame.Closed
        val transition = CapsuleTransition(state.frame, opening, state.presented == HomePanel.SEARCH)
        val startDrag = sheetDragOffset.value
        if (!reducedMotion && state.frame != destination) {
            animate(0f, transition.duration.toFloat(), animationSpec = tween(transition.duration, easing = LinearEasing)) { ms, _ ->
                state.frame = transition.at(ms)
            }
        }
        state.frame = destination
        if (!opening && state.active == null) {
            rawDragOffset = 0f
            sheetDragOffset.snapTo(0f)
            state.presented = null
        } else if (startDrag != 0f) {
            sheetDragOffset.snapTo(0f)
        }
    }
    val panel = state.presented ?: return
    val isActive = state.active == panel
    val lastGeometry = remember(panel) { PanelGeometry() }
    val morphGeometry = remember(panel) { LiquidMorphGeometry() }
    val contentLayer = key(panel) { rememberGraphicsLayer() }
    val ready by remember(state, panel) {
        derivedStateOf { state.active == panel && state.frame.growth >= Theme.PanelMotion.ContentReady }
    }
    val bodyVisible by remember(state, panel) {
        derivedStateOf { state.active == panel || state.frame.content > .001f }
    }
    val search = panel == HomePanel.SEARCH
    val panelShape = remember { RoundedCornerShape(Theme.Appearance.PanelRadius) }
    val widePanel = LocalWindowLayout.current.isWide
    val bottomSheetDraggable = isActive && !widePanel && (panel == HomePanel.APPEARANCE || panel == HomePanel.SOURCES)
    val dismissInteraction = remember { MutableInteractionSource() }
    val latestOnDismiss by rememberUpdatedState(onDismiss)

    fun settleSheetDrag(currentDrag: Float, velocityY: Float) {
        val minDistanceDismissPx = max(dismissThresholdPx, lastGeometry.bodyHeight * 0.30f)
        val shouldDismiss = currentDrag >= minDistanceDismissPx ||
            (currentDrag >= flickMinDistancePx && velocityY >= flickVelocityThresholdPx)
        rawDragOffset = 0f
        if (shouldDismiss) {
            latestOnDismiss()
        } else {
            scope.launch {
                sheetDragOffset.animateTo(
                    0f,
                    if (reducedMotion) snap() else spring(Spring.DampingRatioNoBouncy, 440f),
                    initialVelocity = velocityY,
                )
            }
        }
    }

    val grabberState = rememberDraggableState { delta ->
        rawDragOffset += delta
        val display = if (rawDragOffset >= 0f) rawDragOffset
        else AppleMotion.rubberBand(rawDragOffset, dismissFadeRangePx * 0.35f, 0.35f)
        scope.launch { sheetDragOffset.snapTo(display) }
    }
    // 仅在顶部抓手与标题栏区响应下拉收起，设置正文滚动与滑块拖动不再误触发关闭。
    val headerDragModifier = if (bottomSheetDraggable) {
        Modifier.draggable(
            state = grabberState,
            orientation = Orientation.Vertical,
            onDragStarted = { rawDragOffset = sheetDragOffset.value },
            onDragStopped = { velocity -> settleSheetDrag(rawDragOffset.coerceAtLeast(0f), velocity) },
        )
    } else Modifier

    BackHandler(enabled = isActive, onBack = onDismiss)
    val panelSemantics = if (isActive) Modifier.semantics { paneTitle = panel.title } else Modifier
    val scrimAction = if (isActive) Modifier.clickable(
        interactionSource = dismissInteraction, indication = null, onClick = onDismiss,
    ) else Modifier
    // 吸收面板空白处的误点释放事件，防止穿透到底层遮罩导致意外关闭；不消费按下/移动，零干扰滚动与按钮。
    val absorbPanelTap = if (isActive) Modifier.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val event = awaitPointerEvent()
                for (change in event.changes) {
                    if (!change.pressed && change.previousPressed && !change.isConsumed) {
                        change.consume()
                    }
                }
            }
        }
    } else Modifier
    Box(Modifier.fillMaxSize().then(panelSemantics)) {
        Box(Modifier.matchParentSize().graphicsLayer {
            val dragFade = (1f - (sheetDragOffset.value / dismissFadeRangePx).coerceIn(0f, 0.72f))
            alpha = state.frame.growth.coerceIn(0f, 1f) * dragFade
        }.background(Theme.Appearance.PanelScrim).then(scrimAction))
        val flushBottomSheet = !widePanel && panel == HomePanel.APPEARANCE
        Layout(
            modifier = Modifier.fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                .statusBarsPadding().navigationBarsPadding().imePadding()
                .padding(
                    start = Theme.Space.Medium,
                    end = Theme.Space.Medium,
                    top = Theme.Space.Small,
                    bottom = if (flushBottomSheet) 0.dp else Theme.Space.Small,
                )
                .onGloballyPositioned { measuredContainerOrigin = it.localToRoot(Offset.Zero) },
            content = {
                LiquidMorphGlassSurface(
                    geometry = morphGeometry,
                    beforeDraw = { state.frame; sheetDragOffset.value },
                    usePageBackdrop = true,
                )
                if (isActive) savedPanels.SaveableStateProvider(panel.name) {
                    val scroll = when (panel) {
                        HomePanel.APPEARANCE, HomePanel.SEARCH -> Modifier
                        else -> Modifier.verticalScroll(rememberScrollState())
                    }
                    Column(
                        Modifier.then(absorbPanelTap).drawWithContent {
                            contentLayer.record { this@drawWithContent.drawContent() }
                            drawLayer(contentLayer)
                        }.then(scroll).then(if (ready) Modifier else Modifier.clearAndSetSemantics { }),
                    ) {
                        if (bottomSheetDraggable) {
                            Box(
                                Modifier.fillMaxWidth()
                                    .then(headerDragModifier)
                                    .padding(top = Theme.Space.Small, bottom = Theme.Space.Tiny),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    Modifier.width(36.dp).height(4.dp)
                                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                                        .background(Theme.Colors.Muted.copy(alpha = .45f)),
                                )
                            }
                        }
                        Box(Modifier.fillMaxWidth()) {
                            CompositionLocalProvider(LocalSheetHeaderDrag provides headerDragModifier) {
                                content(panel, ready)
                            }
                        }
                    }
                } else if (bodyVisible) {
                    // Keep the shrinking visuals without retaining the panel's hit targets.
                    Spacer(Modifier.drawBehind { drawLayer(contentLayer) })
                }
                if (search) {
                    Box(contentAlignment = Alignment.Center) {
                        if (isActive) IconAction("关闭搜索", Theme.IconPaths.Close, onDismiss)
                        else AppIcon(Theme.IconPaths.Close)
                    }
                }
                Box(
                    Modifier.clip(RoundedCornerShape(Theme.Radius.Pill)).clearAndSetSemantics { },
                    contentAlignment = Alignment.Center,
                ) {
                    when (panel) {
                        HomePanel.SOURCES -> SourceCapsuleLabel(sourceLabel, statusColor = sourceStatusColor)
                        HomePanel.SEARCH -> AppIcon(Theme.IconPaths.Search)
                        HomePanel.APPEARANCE -> AppIcon(Theme.IconPaths.Settings)
                    }
                }
            },
        ) { measurables, constraints ->
            val width = constraints.maxWidth
            val height = constraints.maxHeight
            // 分屏 + 输入法将可用高度压到 0 时直接返回空布局，防止 coerceIn(1, 0) 触发崩溃。
            if (width <= 0 || height <= 0) {
                morphGeometry.active = false
                return@Layout layout(width.coerceAtLeast(0), height.coerceAtLeast(0)) {}
            }
            val touch = Theme.Size.Touch.toPx()
            val source = state.origin ?: state.anchors[panel]
            source?.translate(-containerOrigin)
                ?.takeIf { !it.isEmpty && it.bottom > 0f && it.top < height && it.right > 0f && it.left < width }
                ?.let { lastGeometry.anchor = it }
            val anchor = lastGeometry.anchor ?: Rect(width - touch, 0f, width.toFloat(), touch)
            val targetWidth = width.coerceAtMost(Theme.PanelMotion.MaxWidth.roundToPx()).coerceAtLeast(1)
            val targetX = (width - targetWidth) / 2f
            val barHeight = touch.coerceAtMost(height.toFloat())
            val barY = resolveSearchBarTopPx(anchor.center.y, barHeight, height.toFloat(), Theme.Space.Small.toPx())
            val gap = Theme.Space.Small.toPx()
            val below = anchor.bottom + 18.dp.toPx()
            val centered = widePanel
            val maxPanel = (if (widePanel) Theme.Layout.PanelMaxHeightWide else Theme.Appearance.PanelMaxHeight).roundToPx()
            val limit = when {
                search -> (height - barY).roundToInt()
                centered || panel == HomePanel.APPEARANCE -> height
                else -> (height - below).roundToInt().coerceAtLeast(220.dp.roundToPx())
            }.coerceIn(1, min(maxPanel, height))
            val body = if (bodyVisible) {
                val constraints = if (isActive) Constraints(targetWidth, targetWidth, 0, limit)
                    else Constraints.fixed(targetWidth, lastGeometry.bodyHeight.coerceIn(1, limit))
                measurables[1].measure(constraints).also { if (isActive) lastGeometry.bodyHeight = it.height }
            } else null
            val bodyHeight = lastGeometry.bodyHeight.coerceIn(1, limit)
            val targetY = when {
                search -> barY
                centered -> (height - bodyHeight) / 2f
                panel == HomePanel.APPEARANCE -> (height - bodyHeight).toFloat()
                else -> min(below, (height - bodyHeight).toFloat())
            }
            val pose = state.frame
            val settled = pose.growth.coerceIn(0f, 1f)
            val cancelSize = min(barHeight, targetWidth * .35f)
            val fieldWidth = (targetWidth - cancelSize - gap).coerceAtLeast(1f)
            val field = Rect(targetX, barY, targetX + fieldWidth, barY + barHeight)
            val cancelCenter = Offset(targetX + targetWidth - cancelSize / 2f, field.center.y)
            val panelRadius = Theme.Appearance.PanelRadius.toPx()
            val frame = if (search) {
                val half = cancelSize * pose.cancel * .5f
                val shift = Offset(half, half)
                DropBounds(pose.searchBounds(anchor, field, density.density),
                    Rect(cancelCenter - shift, cancelCenter + shift), touch)
            } else {
                val top = targetY + sheetDragOffset.value
                val target = Rect(targetX, top, targetX + targetWidth, top + bodyHeight)
                pose.popupBounds(anchor, target, panelRadius, density.density)
            }

            // 搜索栏需与右侧取消圆钮做液态桥接；普通面板采用单体连续玻璃展开/收回，避免分离孤点与异形凸起。
            val surface = frame.surface
            val drop = frame.drop
            val showDrop = search && pose.cancel > .001f
            val bounds = if (!showDrop) surface else Rect(
                min(drop.left, surface.left), min(drop.top, surface.top),
                max(drop.right, surface.right), max(drop.bottom, surface.bottom),
            )
            val pad = 16.dp.toPx()
            val left = floor(bounds.left - pad).toInt()
            val top = floor(bounds.top - pad).toInt()
            val origin = Offset(left.toFloat(), top.toFloat())
            morphGeometry.active = true
            morphGeometry.anchorLocal = if (showDrop) drop.translate(-origin) else Rect.Zero
            morphGeometry.anchorRadiusPx = drop.height / 2f
            morphGeometry.panelLocal = surface.translate(-origin)
            morphGeometry.panelRadiusPx = frame.radius
            morphGeometry.overlapFilletPx = if (search) 18.dp.toPx() * pose.fieldLift else 0f
            morphGeometry.expansion = if (search) 0f else settled
            val glass = measurables[0].measure(Constraints.fixed(
                (ceil(bounds.right + pad).toInt() - left).coerceAtLeast(1),
                (ceil(bounds.bottom + pad).toInt() - top).coerceAtLeast(1),
            ))
            val cancel = if (search) {
                val side = cancelSize.roundToInt().coerceAtLeast(1)
                measurables[measurables.lastIndex - 1].measure(Constraints.fixed(side, side))
            } else null
            val glyph = measurables.last().measure(Constraints.fixed(
                anchor.width.roundToInt().coerceAtLeast(1), anchor.height.roundToInt().coerceAtLeast(1)))
            val iconBounds = if (search) anchor.inflate(pose.swell * 2.8.dp.toPx()) else surface
            val blur = if (search || reducedMotion) 0f else 3.dp.toPx() * (1f - pose.content)
            layout(width, height) {
                glass.place(left, top)
                if (body != null && pose.content > .001f) {
                    if (search) {
                        body.placeWithLayer(targetX.roundToInt(), barY.roundToInt()) {
                            alpha = pose.content
                            translationX = (surface.left - field.left) * .25f
                        }
                    } else {
                        val scale = frame.contentScale(targetWidth.toFloat(), bodyHeight.toFloat(), panelRadius)
                        val x = surface.center.x - targetWidth * .5f
                        val y = surface.center.y - bodyHeight * .5f
                        val dynamicShape = if (settled >= 0.99f) panelShape else RoundedCornerShape(frame.radius)
                        body.placeWithLayer(x.roundToInt(), y.roundToInt()) {
                            transformOrigin = TransformOrigin.Center
                            translationX = x - x.roundToInt()
                            translationY = y - y.roundToInt()
                            scaleX = scale
                            scaleY = scale
                            alpha = pose.content
                            shape = dynamicShape
                            clip = true
                            renderEffect = if (blur > .5f && android.os.Build.VERSION.SDK_INT >= 31) BlurEffect(blur, blur) else null
                        }
                    }
                }
                if (cancel != null && pose.cancel > .001f) {
                    cancel.placeWithLayer((cancelCenter.x - cancelSize / 2f).roundToInt(),
                        (cancelCenter.y - cancelSize / 2f).roundToInt()) {
                        scaleX = pose.cancel
                        scaleY = pose.cancel
                        alpha = pose.cancel
                    }
                }
                if (pose.glyph > .001f) {
                    val glyphScaleX = if (search) iconBounds.width / glyph.width.coerceAtLeast(1)
                    else (iconBounds.width / glyph.width.coerceAtLeast(1)).coerceIn(0.82f, 1.15f)
                    val glyphScaleY = if (search) iconBounds.height / glyph.height.coerceAtLeast(1)
                    else (iconBounds.height / glyph.height.coerceAtLeast(1)).coerceIn(0.82f, 1.15f)
                    glyph.placeWithLayer((iconBounds.center.x - glyph.width * .5f).roundToInt(),
                        (iconBounds.center.y - glyph.height * .5f).roundToInt()) {
                        scaleX = glyphScaleX
                        scaleY = glyphScaleY
                        alpha = pose.glyph
                    }
                }
            }
        }
    }
}

private class PanelGeometry {
    var bodyHeight = 1
    var anchor: Rect? = null
}
