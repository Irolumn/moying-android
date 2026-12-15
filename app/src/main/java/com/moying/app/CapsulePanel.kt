package com.moying.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class HomePanel(val title: String) {
    SOURCES("片源与导入"), SEARCH("搜索影片"), APPEARANCE("设置"), CACHE("离线缓存"), FAVORITES("我的收藏"),
}

/** Swell near the anchor, then settle fully before the panel switches to its resting material. */
internal fun panelDropPulse(progress: Float): Float {
    val t = (progress / .78f).coerceIn(0f, 1f)
    return 6.75f * t * (1f - t) * (1f - t)
}

/** 底部设置面板顶部标题栏专用的下拉收起修饰符，避免正文滚动/滑块拖动误触关闭。 */
internal val LocalSheetHeaderDrag = compositionLocalOf<Modifier> { Modifier }

@Stable
internal class CapsulePanelState(initial: HomePanel? = null) {
    var active by mutableStateOf(initial)
        private set
    var presented by mutableStateOf(initial)
        internal set
    internal val progress = Animatable(if (initial == null) 0f else 1f)
    internal val widthProgress = Animatable(if (initial == null) 0f else 1f)
    internal val anchors = mutableStateMapOf<HomePanel, Rect>()

    fun open(panel: HomePanel) { presented = panel; active = panel }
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

/** 首页顶栏与片源面板开合共用同一套胶囊内容，避免打开或关闭时在「片源」与实际片源名之间闪烁跳跃。 */
@Composable
internal fun SourceCapsuleLabel(
    name: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier.height(Theme.Size.Touch).widthIn(max = 132.dp)
            .then(if (onClick != null) Modifier.hapticClickable(onClick = onClick) else Modifier)
            .padding(horizontal = Theme.Space.Medium),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
    ) {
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
    LaunchedEffect(state.active, reducedMotion) {
        val opening = state.active != null
        val target = if (opening) 1f else 0f
        // Width leads on the way out. On return the content folds first, then the capsule settles.
        val search = state.presented == HomePanel.SEARCH
        val widthSpec = when {
            reducedMotion -> snap<Float>()
            opening -> spring(.77f, if (search) 410f else 330f, Theme.PanelMotion.SettleThreshold)
            else -> spring(.86f, if (search) 530f else 455f, Theme.PanelMotion.SettleThreshold)
        }
        val heightSpec = when {
            reducedMotion -> snap<Float>()
            opening -> spring(.84f, if (search) 315f else 255f, Theme.PanelMotion.SettleThreshold)
            else -> spring(.90f, if (search) 650f else 570f, Theme.PanelMotion.SettleThreshold)
        }
        coroutineScope {
            launch { state.widthProgress.animateTo(target, widthSpec) }
            launch { sheetDragOffset.animateTo(0f, heightSpec) }
            state.progress.animateTo(target, heightSpec)
        }
        if (state.active == null) {
            rawDragOffset = 0f
            sheetDragOffset.snapTo(0f)
            state.presented = null
        }
    }
    val panel = state.presented ?: return
    val isActive = state.active == panel
    val lastGeometry = remember(panel) { PanelGeometry() }
    val morphGeometry = remember(panel) { LiquidMorphGeometry() }
    val contentLayer = key(panel) { rememberGraphicsLayer() }
    val movingShape = remember(state, lastGeometry) { CapsuleMorphShape(state, lastGeometry) }
    val ready by remember(state, panel) { derivedStateOf { state.active == panel && state.progress.value >= Theme.PanelMotion.ContentReady } }
    val bodyVisible by remember(state, panel) { derivedStateOf { state.active == panel || state.progress.value > Theme.PanelMotion.ContentStart } }
    val widePanel = LocalWindowLayout.current.isWide
    val bottomSheetDraggable = isActive && !widePanel && panel == HomePanel.APPEARANCE
    val dismissInteraction = remember { MutableInteractionSource() }
    val anchorDismissInteraction = remember { MutableInteractionSource() }
    var containerOrigin by remember { mutableStateOf(Offset.Zero) }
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
            alpha = (state.progress.value.coerceIn(0f, 1f) * dragFade).coerceIn(0f, 1f)
        }.background(Theme.Appearance.PanelScrim).then(scrimAction))
        Layout(
            modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()
                .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small)
                .onGloballyPositioned { containerOrigin = it.localToRoot(Offset.Zero) },
            content = {
                LiquidMorphGlassSurface(
                    geometry = morphGeometry,
                    beforeDraw = { state.widthProgress.value; state.progress.value },
                )
                AmbientGlassSurface(
                    modifier = absorbPanelTap,
                    shape = movingShape,
                    lightResponse = false,
                    style = CatalogGlassStyle.OSHIN_PANEL,
                    panelExpansionProvider = { state.progress.value.coerceIn(0f, 1f) },
                ) {}
                AmbientGlassSurface(
                    shape = RoundedCornerShape(Theme.Radius.Pill),
                    lightResponse = false,
                    style = CatalogGlassStyle.SCROLL,
                ) {}
                if (isActive) savedPanels.SaveableStateProvider(panel.name) {
                    val scroll = when (panel) {
                        HomePanel.APPEARANCE, HomePanel.FAVORITES -> Modifier
                        else -> Modifier.verticalScroll(rememberScrollState())
                    }
                    Column(
                        Modifier.drawWithContent {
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
                Box(
                    Modifier
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .then(
                            if (isActive) Modifier.clickable(
                                interactionSource = anchorDismissInteraction,
                                indication = null,
                                onClick = onDismiss,
                            ) else Modifier,
                        )
                        .clearAndSetSemantics { },
                    contentAlignment = Alignment.Center,
                ) {
                    when (panel) {
                        HomePanel.SOURCES -> SourceCapsuleLabel(sourceLabel)
                        HomePanel.SEARCH -> AppIcon(Theme.IconPaths.Search)
                        HomePanel.APPEARANCE -> AppIcon(Theme.IconPaths.Appearance)
                        HomePanel.CACHE -> AppIcon(Theme.IconPaths.Download)
                        HomePanel.FAVORITES -> AppIcon(Theme.IconPaths.Bookmark)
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
            state.anchors[panel]?.translate(-containerOrigin)
                ?.takeIf { !it.isEmpty && it.bottom > 0f && it.top < height && it.right > 0f && it.left < width }
                ?.let { lastGeometry.anchor = it }
            val anchor = lastGeometry.anchor
                ?: Rect(width - Theme.Size.Touch.toPx(), 0f, width.toFloat(), Theme.Size.Touch.toPx())
            val isTopPopover = !widePanel && panel != HomePanel.APPEARANCE && panel != HomePanel.FAVORITES
            val popoverGapPx = 18.dp.toPx()
            val targetWidth = width.coerceAtMost(Theme.PanelMotion.MaxWidth.roundToPx()).coerceAtLeast(1)
            val baseMaxHeight = height.coerceAtMost((if (widePanel) Theme.Layout.PanelMaxHeightWide
                else Theme.Appearance.PanelMaxHeight).roundToPx()).coerceAtLeast(1)
            val targetMaxHeight = if (isTopPopover) {
                (height - (anchor.bottom + popoverGapPx).roundToInt())
                    .coerceAtLeast(220.dp.roundToPx().coerceAtMost(height))
                    .coerceAtMost(baseMaxHeight)
                    .coerceAtLeast(1)
            } else baseMaxHeight
            val body = if (bodyVisible) {
                val closingHeight = lastGeometry.bodyHeight.coerceIn(1, targetMaxHeight)
                val bodyConstraints = if (isActive) {
                    Constraints(minWidth = targetWidth, maxWidth = targetWidth, maxHeight = targetMaxHeight)
                } else Constraints.fixed(targetWidth, closingHeight)
                measurables[3].measure(bodyConstraints).also { if (isActive) lastGeometry.bodyHeight = it.height }
            } else null
            val bodyHeight = lastGeometry.bodyHeight.coerceIn(1, targetMaxHeight)
            val targetX = (width - targetWidth) / 2f
            // 顶部触发的弹窗落在源按钮下方 18dp，与底栏/居中弹窗一样留出清晰间距，让按钮↔面板拉丝融桥与断丝完整可见。
            val targetY = when {
                widePanel || panel == HomePanel.FAVORITES -> (height - bodyHeight) / 2f
                panel == HomePanel.APPEARANCE -> (height - bodyHeight).toFloat()
                else -> (anchor.bottom + popoverGapPx).coerceAtMost((height - bodyHeight).coerceAtLeast(0).toFloat())
            }
            val rawHorizontal = state.widthProgress.value
            val rawVertical = state.progress.value
            val horizontal = rawHorizontal.coerceIn(0f, 1f)
            val vertical = rawVertical.coerceIn(0f, 1f)
            val visibility = vertical
            val pulse = if (reducedMotion) 0f else panelDropPulse(vertical)
            val swell = 2.4.dp.toPx() * pulse
            // 克制微弹呼吸感，不再出现夸张弹跳。
            val bounceScaleX = if (reducedMotion) 1f else (1f + (rawHorizontal - 1f).coerceIn(-0.02f, 0.05f) * 0.22f)
            val bounceScaleY = if (reducedMotion) 1f else (1f + (rawVertical - 1f).coerceIn(-0.02f, 0.05f) * 0.26f)
            val frameWidth = interpolate(anchor.width, targetWidth.toFloat(), horizontal).roundToInt().coerceIn(1, width.coerceAtLeast(1))
            val frameHeight = interpolate(anchor.height, bodyHeight.toFloat(), vertical).roundToInt().coerceIn(1, height.coerceAtLeast(1))
            val x = interpolate(anchor.left, targetX, horizontal).roundToInt().coerceIn(0, (width - frameWidth).coerceAtLeast(0))
            // 统一线性纵向轨迹：展开初期紧贴源按钮拉出规整悬链面液桥，中后段干脆收细断丝，绝不提前弹出乱块。
            val travelY = vertical
            val y = (interpolate(anchor.top, targetY, travelY) + sheetDragOffset.value).roundToInt().coerceAtLeast(0)
            val radius = interpolate(anchor.height / 2f, Theme.Appearance.PanelRadius.toPx(), visibility)
            val panelRect = Rect(x.toFloat(), y.toFloat(), (x + frameWidth).toFloat(), (y + frameHeight).toFloat())
            val dxGap = max(0f, max(panelRect.left - anchor.right, anchor.left - panelRect.right))
            val dyGap = max(0f, max(panelRect.top - anchor.bottom, anchor.top - panelRect.bottom))
            val gapPx = hypot(dxGap, dyGap)

            val anchorR = min(anchor.width, anchor.height) * 0.5f
            val maxBridgeGap = min(anchorR * 2.2f, 52.dp.toPx()).coerceAtLeast(12.dp.toPx())
            val thinStartGap = anchorR * 0.45f
            val gapStretch = ((gapPx - thinStartGap) / (maxBridgeGap - thinStartGap).coerceAtLeast(1f)).coerceIn(0f, 1f)
            if (!isActive || visibility < 0.08f) lastGeometry.openBridgeBroken = false
            val rawStretch = if (isActive) {
                val openPhaseStretch = ((visibility - 0.34f) / (0.76f - 0.34f)).coerceIn(0f, 1f)
                max(gapStretch, openPhaseStretch)
            } else {
                // 关闭时大面板先收缩靠近，仅在最后一段接近按钮时重建规整液桥吸入按钮，绝不在满宽卡片上鼓包。
                val closePhaseStretch = ((visibility - 0.14f) / (0.60f - 0.14f)).coerceIn(0f, 1f)
                max(gapStretch, closePhaseStretch)
            }
            if (isActive && rawStretch >= 0.995f) lastGeometry.openBridgeBroken = true
            val stretch = if (reducedMotion || (isActive && lastGeometry.openBridgeBroken)) 1f else rawStretch
            val smoothS = stretch * stretch * (3f - 2f * stretch)

            // 端部半宽与小润湿倒角（按按钮半径 R 尺度约束：4–7dp，保证按钮与面板轮廓规整不鼓包）。
            val neckEndA = anchorR * 0.54f
            val neckEndP = anchorR * 0.68f
            val maxEnd = max(neckEndA, neckEndP)
            val fullWaist = anchorR * (0.40f + 0.12f * pulse)
            val anchorFilletBase = 5.5.dp.toPx()
            val panelFilletBase = 7.0.dp.toPx()
            val neckWaist: Float
            val anchorFilletPx: Float
            val panelFilletPx: Float
            if (smoothS <= 0.68f) {
                val u = smoothS / 0.68f
                neckWaist = fullWaist * (1f - u)
                anchorFilletPx = anchorFilletBase * (1f - 0.25f * u)
                panelFilletPx = panelFilletBase * (1f - 0.25f * u)
            } else {
                // 过零后腰径平滑转负，自动分裂为两端对称液滴尖端回缩入按钮与面板，零跳变断丝。
                val retract = ((smoothS - 0.68f) / 0.32f).coerceIn(0f, 1f)
                neckWaist = -(maxEnd + 2.dp.toPx()) * retract
                anchorFilletPx = anchorFilletBase * 0.75f * (1f - retract)
                panelFilletPx = panelFilletBase * 0.75f * (1f - retract)
            }

            // 按本趟目标路径锁定连接边，避免中途方向切换；面板端附着点安全钳在直边内，绝不拉歪圆角。
            val anchorAbove = (targetY + bodyHeight * 0.5f) >= anchor.center.y
            val pAx = anchor.center.x
            val pAy = if (anchorAbove) anchor.bottom - anchorR * 0.35f else anchor.top + anchorR * 0.35f
            val safeInset = min(radius + neckEndP + panelFilletBase, panelRect.width * 0.5f)
            val pPx = pAx.coerceIn(panelRect.left + safeInset, panelRect.right - safeInset)
            val pPy = if (anchorAbove) panelRect.top + min(radius * 0.32f, 7.dp.toPx()) else panelRect.bottom - min(radius * 0.32f, 7.dp.toPx())
            val hasStraightEdge = panelRect.width >= anchor.width * 1.12f
            val bridgeActive = !reducedMotion && visibility > 0.015f && stretch < 0.995f &&
                abs(pPy - pAy) >= 6.dp.toPx() && hasStraightEdge
            // 刚从按钮萌出且仍有重合时用克制的小融合圆角维持单一胶囊平滑过渡。
            val overlapFactor = (1f - (gapPx / 6.dp.toPx()).coerceIn(0f, 1f)) * (1f - smoothS)
            val overlapFilletPx = if (!reducedMotion && visibility > 0.01f && overlapFactor > 0.01f) {
                8.dp.toPx() * overlapFactor
            } else 0f
            val neckVisualStrength = if (bridgeActive) {
                val rampIn = ((smoothS - 0.04f) / 0.18f).coerceIn(0f, 1f)
                val rampOut = (1f - ((smoothS - 0.62f) / 0.28f).coerceIn(0f, 1f))
                rampIn * rampOut
            } else 0f

            val restingBlend = if (reducedMotion) 1f else ((visibility - 0.91f) / 0.07f).coerceIn(0f, 1f)
            val morphActive = !reducedMotion && restingBlend < 0.999f

            // 外扩绘制边界留白（含倒角、桥肩、描边与抗锯齿余量），彻底消除边缘被裁成平边直线的穿帮。
            val bleedPx = ceil(max(max(anchorFilletPx, panelFilletPx), overlapFilletPx) + 12.dp.toPx()).toInt()
            val bridgeMinX = if (bridgeActive) min(pAx - neckEndA, pPx - neckEndP) else anchor.left
            val bridgeMaxX = if (bridgeActive) max(pAx + neckEndA, pPx + neckEndP) else anchor.right
            val bridgeMinY = if (bridgeActive) min(pAy, pPy) else anchor.top
            val bridgeMaxY = if (bridgeActive) max(pAy, pPy) else anchor.bottom
            val unionLeft = (floor(min(min(anchor.left, panelRect.left), bridgeMinX)).toInt() - bleedPx).coerceIn(0, (width - 1).coerceAtLeast(0))
            val unionTop = (floor(min(min(anchor.top, panelRect.top), bridgeMinY)).toInt() - bleedPx).coerceIn(0, (height - 1).coerceAtLeast(0))
            val unionRight = (ceil(max(max(anchor.right, panelRect.right), bridgeMaxX)).toInt() + bleedPx).coerceIn(unionLeft + 1, width.coerceAtLeast(unionLeft + 1))
            val unionBottom = (ceil(max(max(anchor.bottom, panelRect.bottom), bridgeMaxY)).toInt() + bleedPx).coerceIn(unionTop + 1, height.coerceAtLeast(unionTop + 1))
            val unionW = (unionRight - unionLeft).coerceAtLeast(1)
            val unionH = (unionBottom - unionTop).coerceAtLeast(1)

            morphGeometry.active = morphActive
            morphGeometry.anchorLocal = anchor.inflate(swell).translate(-unionLeft.toFloat(), -unionTop.toFloat())
            morphGeometry.anchorRadiusPx = anchor.height / 2f + swell
            morphGeometry.panelLocal = panelRect.translate(-unionLeft.toFloat(), -unionTop.toFloat())
            morphGeometry.panelRadiusPx = radius
            morphGeometry.bridgePointA = Offset(pAx - unionLeft.toFloat(), pAy - unionTop.toFloat())
            morphGeometry.bridgePointP = Offset(pPx - unionLeft.toFloat(), pPy - unionTop.toFloat())
            morphGeometry.neckEndA = neckEndA
            morphGeometry.neckEndP = neckEndP
            morphGeometry.neckWaist = neckWaist
            morphGeometry.bridgeActive = bridgeActive
            morphGeometry.anchorFilletPx = anchorFilletPx
            morphGeometry.panelFilletPx = panelFilletPx
            morphGeometry.overlapFilletPx = overlapFilletPx
            morphGeometry.neckVisualStrength = neckVisualStrength
            morphGeometry.expansion = visibility

            val morphGlass = measurables[0].measure(
                Constraints.fixed(if (morphActive) unionW else 1, if (morphActive) unionH else 1),
            )
            val restingPanelGlass = measurables[1].measure(Constraints.fixed(frameWidth, frameHeight))
            val anchorW = anchor.width.roundToInt().coerceAtLeast(1)
            val anchorH = anchor.height.roundToInt().coerceAtLeast(1)
            val restingAnchorGlass = measurables[2].measure(Constraints.fixed(anchorW, anchorH))
            val glyph = measurables.last().measure(Constraints.fixed(anchorW, anchorH))
            val anchorX = anchor.left.roundToInt().coerceIn(0, (width - anchorW).coerceAtLeast(0))
            val anchorY = anchor.top.roundToInt().coerceIn(0, (height - anchorH).coerceAtLeast(0))

            layout(width, height) {
                // 先在底层以完整不透明度绘制静止态按钮与面板，再在其上淡出完全同色的融桥层，彻底消除双半透叠乘导致的瞬间透暗/闪色。
                if (restingBlend > 0.001f) {
                    restingAnchorGlass.place(anchorX, anchorY)
                    restingPanelGlass.placeWithLayer(x, y) {
                        scaleX = bounceScaleX
                        scaleY = bounceScaleY
                    }
                }
                if (morphActive) {
                    morphGlass.placeWithLayer(unionLeft, unionTop) {
                        alpha = 1f - restingBlend
                    }
                }
                // 仅当面板展开宽度与高度足够完整容纳正文时才渐显，收起时先干净淡出再缩窄，杜绝半截文字裁切穿帮。
                val widthFit = ((frameWidth / targetWidth.toFloat()) - 0.76f) / 0.21f
                val heightFit = ((frameHeight / bodyHeight.toFloat()) - 0.68f) / 0.26f
                val rawContentAlpha = if (reducedMotion) visibility else min(widthFit, heightFit).coerceIn(0f, 1f)
                val contentAlpha = rawContentAlpha * rawContentAlpha * (3f - 2f * rawContentAlpha)
                val contentScale = if (reducedMotion) 1f else (0.965f + 0.035f * contentAlpha)
                if (contentAlpha > 0.002f) {
                    body?.placeWithLayer(x, y) {
                        alpha = contentAlpha
                        scaleX = bounceScaleX * contentScale
                        scaleY = bounceScaleY * contentScale
                        shape = PanelRevealShape(frameWidth.toFloat(), frameHeight.toFloat(), radius)
                        clip = true
                    }
                }
                // 源胶囊图标始终留在原按钮位，展开期间清晰展示“面板从这枚按钮里拉丝扯出”，点击也可顺滑吸回关闭。
                glyph.placeWithLayer(anchorX, anchorY) {
                    scaleX = 1f + .055f * pulse
                    scaleY = 1f + .055f * pulse
                }
            }
        }
    }
}

// Written during active measurement and reused by the reverse morph after the body leaves composition.
private class PanelGeometry {
    var bodyHeight = 1
    var anchor: Rect? = null
    var openBridgeBroken = false
}

private fun interpolate(start: Float, end: Float, fraction: Float) = start + (end - start) * fraction

private class CapsuleMorphShape(private val state: CapsulePanelState, private val geometry: PanelGeometry) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val radius = with(density) {
            val start = (geometry.anchor?.height ?: Theme.Size.Touch.toPx()) / 2f
            interpolate(start, Theme.Appearance.PanelRadius.toPx(), state.progress.value.coerceIn(0f, 1f))
        }
        return Outline.Rounded(RoundRect(0f, 0f, size.width, size.height, CornerRadius(radius)))
    }
}

private class PanelRevealShape(private val width: Float, private val height: Float, private val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rounded(RoundRect(0f, 0f, width, height, CornerRadius(radius)))
}
