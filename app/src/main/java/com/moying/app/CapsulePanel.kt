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
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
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
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class HomePanel(val title: String) {
    SOURCES("片源与导入"), SEARCH("搜索影片"), APPEARANCE("主题与背景"), CACHE("离线缓存"), FAVORITES("我的收藏"),
}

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
    val dismissThresholdPx = with(density) { 120.dp.toPx() }
    val dismissFadeRangePx = with(density) { 280.dp.toPx() }
    val sheetDragOffset = remember { Animatable(0f) }
    LaunchedEffect(state.active, reducedMotion) {
        val opening = state.active != null
        val target = if (opening) 1f else 0f
        // 克制顺滑的液态粘滞弹簧：弹性收敛不夸张，并留出清晰可感的拉丝融桥→收细断丝过渡节奏。
        val widthSpec = if (reducedMotion) snap<Float>() else if (opening) {
            spring(0.82f, 290f, Theme.PanelMotion.SettleThreshold)
        } else {
            spring(0.88f, 340f, Theme.PanelMotion.SettleThreshold)
        }
        val heightSpec = if (reducedMotion) snap<Float>() else if (opening) {
            spring(0.78f, 235f, Theme.PanelMotion.SettleThreshold)
        } else {
            spring(0.86f, 285f, Theme.PanelMotion.SettleThreshold)
        }
        coroutineScope {
            launch { state.widthProgress.animateTo(target, widthSpec) }
            launch { sheetDragOffset.animateTo(0f, heightSpec) }
            state.progress.animateTo(target, heightSpec)
        }
        if (state.active == null) {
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

    fun settleSheetDrag(velocityY: Float) {
        val current = sheetDragOffset.value
        val projected = current + AppleMotion.projectMomentum(velocityY)
        if (projected >= dismissThresholdPx) {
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

    val sheetNestedScroll = remember(bottomSheetDraggable, dismissThresholdPx, reducedMotion) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (!bottomSheetDraggable || source != NestedScrollSource.UserInput) return Offset.Zero
                val current = sheetDragOffset.value
                if (current > 0f && available.y < 0f) {
                    val consumedY = maxOf(available.y, -current)
                    scope.launch { sheetDragOffset.snapTo((current + consumedY).coerceAtLeast(0f)) }
                    return Offset(0f, consumedY)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!bottomSheetDraggable || source != NestedScrollSource.UserInput) return Offset.Zero
                if (available.y > 0f) {
                    val next = (sheetDragOffset.value + available.y).coerceAtLeast(0f)
                    scope.launch { sheetDragOffset.snapTo(next) }
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!bottomSheetDraggable || sheetDragOffset.value <= 0f) return Velocity.Zero
                settleSheetDrag(available.y)
                return available
            }
        }
    }

    BackHandler(enabled = isActive, onBack = onDismiss)
    val panelSemantics = if (isActive) Modifier.semantics { paneTitle = panel.title } else Modifier
    val scrimAction = if (isActive) Modifier.clickable(
        interactionSource = dismissInteraction, indication = null, onClick = onDismiss,
    ) else Modifier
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
                    progressProvider = { state.progress.value },
                )
                AmbientGlassSurface(
                    modifier = Modifier.appleFloatingShadow(movingShape, elevation = 24.dp),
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
                    val dragWrapper = if (bottomSheetDraggable) Modifier.nestedScroll(sheetNestedScroll) else Modifier
                    Column(
                        Modifier.drawWithContent {
                            contentLayer.record { this@drawWithContent.drawContent() }
                            drawLayer(contentLayer)
                        }.then(dragWrapper).then(scroll).then(if (ready) Modifier else Modifier.clearAndSetSemantics { }),
                    ) {
                        if (bottomSheetDraggable) {
                            val grabberState = rememberDraggableState { delta ->
                                val raw = sheetDragOffset.value + delta
                                val next = if (raw >= 0f) raw else AppleMotion.rubberBand(raw, dismissFadeRangePx * 0.35f, 0.35f)
                                scope.launch { sheetDragOffset.snapTo(next) }
                            }
                            Box(
                                Modifier.fillMaxWidth()
                                    .draggable(
                                        state = grabberState,
                                        orientation = Orientation.Vertical,
                                        onDragStopped = { velocity -> settleSheetDrag(velocity) },
                                    )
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
                            content(panel, ready)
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
            // 顶部触发的弹窗落在源按钮下方 14dp，与底栏/居中弹窗一样留出清晰间距，让按钮↔面板拉丝融桥与断丝完整可见。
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
            // 克制微弹呼吸感，不再出现夸张弹跳。
            val bounceScaleX = if (reducedMotion) 1f else (1f + (rawHorizontal - 1f).coerceIn(-0.02f, 0.05f) * 0.22f)
            val bounceScaleY = if (reducedMotion) 1f else (1f + (rawVertical - 1f).coerceIn(-0.02f, 0.05f) * 0.26f)
            val frameWidth = interpolate(anchor.width, targetWidth.toFloat(), horizontal).roundToInt().coerceIn(1, width.coerceAtLeast(1))
            val frameHeight = interpolate(anchor.height, bodyHeight.toFloat(), vertical).roundToInt().coerceIn(1, height.coerceAtLeast(1))
            val x = interpolate(anchor.left, targetX, horizontal).roundToInt().coerceIn(0, (width - frameWidth).coerceAtLeast(0))
            // 顶部弹窗纵向略先脱离源按钮，在展开中后段留出完整的悬空拉丝水桥与收细断丝视野。
            val travelY = if (isTopPopover) (1f - (1f - vertical) * (1f - vertical)).coerceIn(0f, 1f) else vertical
            val y = (interpolate(anchor.top, targetY, travelY) + sheetDragOffset.value).roundToInt().coerceAtLeast(0)
            val radius = interpolate(anchor.height / 2f, Theme.Appearance.PanelRadius.toPx(), visibility)
            val panelRect = Rect(x.toFloat(), y.toFloat(), (x + frameWidth).toFloat(), (y + frameHeight).toFloat())
            val dxGap = max(0f, max(panelRect.left - anchor.right, anchor.left - panelRect.right))
            val dyGap = max(0f, max(panelRect.top - anchor.bottom, anchor.top - panelRect.bottom))
            val gapPx = hypot(dxGap, dyGap)
            // 数学融桥条件：k > 2 * gap 时形成曲面液柱，随后随 phaseEnvelope 收细至 k < 2 * gap 干净断丝。
            val phaseEnvelope = when {
                reducedMotion -> 0f
                visibility <= 0.01f -> 0f
                visibility < 0.68f -> (visibility / 0.12f).coerceIn(0f, 1f)
                visibility < 0.93f -> {
                    val u = (visibility - 0.68f) / 0.25f
                    (1f - u * u * (3f - 2f * u)).coerceIn(0f, 1f)
                }
                else -> 0f
            }
            val bridgeReachPx = 92.dp.toPx()
            val bridgeFadePx = 56.dp.toPx()
            val distanceGate = 1f - ((gapPx - bridgeReachPx).coerceAtLeast(0f) / bridgeFadePx).coerceIn(0f, 1f)
            val targetK = (gapPx * 2.35f + 46.dp.toPx()).coerceAtMost(240.dp.toPx())
            val fusionRadiusPx = targetK * phaseEnvelope * distanceGate
            val restingBlend = if (reducedMotion) 1f else ((visibility - 0.91f) / 0.07f).coerceIn(0f, 1f)
            val morphActive = !reducedMotion && restingBlend < 0.999f

            val unionLeft = floor(min(anchor.left, panelRect.left)).toInt().coerceIn(0, (width - 1).coerceAtLeast(0))
            val unionTop = floor(min(anchor.top, panelRect.top)).toInt().coerceIn(0, (height - 1).coerceAtLeast(0))
            val unionRight = ceil(max(anchor.right, panelRect.right)).toInt().coerceIn(unionLeft + 1, width.coerceAtLeast(unionLeft + 1))
            val unionBottom = ceil(max(anchor.bottom, panelRect.bottom)).toInt().coerceIn(unionTop + 1, height.coerceAtLeast(unionTop + 1))
            val unionW = (unionRight - unionLeft).coerceAtLeast(1)
            val unionH = (unionBottom - unionTop).coerceAtLeast(1)

            morphGeometry.active = morphActive
            morphGeometry.anchorLocal = anchor.translate(-unionLeft.toFloat(), -unionTop.toFloat())
            morphGeometry.anchorRadiusPx = anchor.height / 2f
            morphGeometry.panelLocal = panelRect.translate(-unionLeft.toFloat(), -unionTop.toFloat())
            morphGeometry.panelRadiusPx = radius
            morphGeometry.fusionRadiusPx = fusionRadiusPx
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
                body?.placeWithLayer(x, y) {
                    alpha = ((visibility - Theme.PanelMotion.ContentStart) / (1f - Theme.PanelMotion.ContentStart)).coerceIn(0f, 1f)
                    scaleX = bounceScaleX
                    scaleY = bounceScaleY
                    shape = PanelRevealShape(frameWidth.toFloat(), frameHeight.toFloat(), radius)
                    clip = true
                }
                // 源胶囊图标始终留在原按钮位，展开期间清晰展示“面板从这枚按钮里拉丝扯出”，点击也可顺滑吸回关闭。
                glyph.place(anchorX, anchorY)
            }
        }
    }
}

// Written during active measurement and reused by the reverse morph after the body leaves composition.
private class PanelGeometry {
    var bodyHeight = 1
    var anchor: Rect? = null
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
