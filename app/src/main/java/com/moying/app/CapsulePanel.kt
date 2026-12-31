package com.moying.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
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
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal enum class HomePanel(val title: String) {
    SOURCES("片源与导入"), SEARCH("搜索影片"), APPEARANCE("设置"),
}

/** 浮层呈现分级：区分就近轻量 Popover、底部全贴边两档 Bottom Sheet、平板居中卡片与全局搜索胶囊。 */
internal enum class CapsulePresentationMode {
    TOP_POPOVER,
    BOTTOM_SHEET,
    CENTERED_DIALOG,
    SEARCH_BAR,
}

/** 手机端标准 Bottom Sheet 两档吸附高度（对标 Apple HIG / composables-core SheetDetent）。 */
internal enum class SheetDetent(val heightFraction: Float) {
    MEDIUM(0.64f),
    LARGE(0.92f),
}

internal enum class SheetDragOutcome {
    DISMISS,
    SNAP_MEDIUM,
    SNAP_LARGE,
}

internal data class PopoverVerticalSlot(
    val topPx: Float,
    val maxHeightPx: Float,
)

internal class SheetDetentControl(
    val current: () -> SheetDetent,
    val setDetent: (SheetDetent) -> Unit,
) {
    fun toggle() {
        setDetent(if (current() == SheetDetent.MEDIUM) SheetDetent.LARGE else SheetDetent.MEDIUM)
    }

    fun expandToLarge() {
        if (current() != SheetDetent.LARGE) setDetent(SheetDetent.LARGE)
    }
}

/** 根据面板类型与窗口宽度决定呈现模式。 */
internal fun resolveCapsulePresentationMode(
    panel: HomePanel,
    widePanel: Boolean,
): CapsulePresentationMode = when {
    panel == HomePanel.SEARCH -> CapsulePresentationMode.SEARCH_BAR
    widePanel -> CapsulePresentationMode.CENTERED_DIALOG
    panel == HomePanel.APPEARANCE -> CapsulePresentationMode.BOTTOM_SHEET
    else -> CapsulePresentationMode.TOP_POPOVER
}

/**
 * 顶部就近 Popover 垂直排版：
 * 正常态紧贴锚点下方展开；键盘弹起压缩可用高度时平滑上移但不越出容器顶部，彻底消除反向盖住触发钮与溢出问题。
 */
internal fun resolveTopPopoverLayout(
    anchorBottomPx: Float,
    containerHeightPx: Float,
    gapPx: Float,
    maxPanelPx: Float,
    minReadablePx: Float,
): PopoverVerticalSlot {
    val safeContainer = containerHeightPx.coerceAtLeast(1f)
    val preferredTop = (anchorBottomPx + gapPx).coerceIn(0f, safeContainer)
    val availableBelow = (safeContainer - preferredTop).coerceAtLeast(0f)
    val targetReadable = min(minReadablePx, safeContainer)
    val top = if (availableBelow >= targetReadable) {
        preferredTop
    } else {
        (safeContainer - targetReadable).coerceIn(0f, preferredTop)
    }
    val maxHeight = min(maxPanelPx, safeContainer - top).coerceAtLeast(1f)
    return PopoverVerticalSlot(topPx = top, maxHeightPx = maxHeight)
}

/** 计算手机端 Bottom Sheet 的目标上限高度（软键盘弹起时自动提升至 94% 确保输入区舒展）。 */
internal fun resolveBottomSheetHeightPx(
    containerHeightPx: Float,
    heightFraction: Float,
    imeVisible: Boolean,
): Int {
    val safeContainer = containerHeightPx.coerceAtLeast(1f)
    val effectiveFraction = if (imeVisible) max(heightFraction, 0.94f) else heightFraction
    return (safeContainer * effectiveFraction.coerceIn(0.42f, 0.96f)).roundToInt().coerceIn(1, safeContainer.roundToInt().coerceAtLeast(1))
}

/** 仲裁 Bottom Sheet 拖拽释放后的落位（支持 Medium ↔ Large 双向吸附与快速甩动收起）。 */
internal fun resolveBottomSheetDragOutcome(
    currentDetent: SheetDetent,
    dragDeltaPx: Float,
    velocityY: Float,
    sheetHeightPx: Float,
    dismissThresholdPx: Float,
    expandThresholdPx: Float,
    flickMinDistPx: Float,
    flickVelThresholdPx: Float,
): SheetDragOutcome = when (currentDetent) {
    SheetDetent.MEDIUM -> {
        val expandUp = dragDeltaPx <= -expandThresholdPx ||
            (dragDeltaPx <= -flickMinDistPx && velocityY <= -flickVelThresholdPx)
        val dismissDown = dragDeltaPx >= max(dismissThresholdPx, sheetHeightPx * 0.28f) ||
            (dragDeltaPx >= flickMinDistPx && velocityY >= flickVelThresholdPx)
        when {
            expandUp -> SheetDragOutcome.SNAP_LARGE
            dismissDown -> SheetDragOutcome.DISMISS
            else -> SheetDragOutcome.SNAP_MEDIUM
        }
    }
    SheetDetent.LARGE -> {
        val dismissFar = dragDeltaPx >= max(dismissThresholdPx * 1.6f, sheetHeightPx * 0.52f) ||
            (dragDeltaPx >= dismissThresholdPx && velocityY >= flickVelThresholdPx * 1.45f)
        val collapseToMedium = dragDeltaPx >= expandThresholdPx ||
            (dragDeltaPx >= flickMinDistPx && velocityY >= flickVelThresholdPx)
        when {
            dismissFar -> SheetDragOutcome.DISMISS
            collapseToMedium -> SheetDragOutcome.SNAP_MEDIUM
            else -> SheetDragOutcome.SNAP_LARGE
        }
    }
}

/** 仲裁顶部就近 Popover 拖拽释放：向上推回触发锚点即可收起。 */
internal fun resolveTopPopoverDismiss(
    dragDeltaPx: Float,
    velocityY: Float,
    dismissThresholdPx: Float,
    flickMinDistPx: Float,
    flickVelThresholdPx: Float,
): Boolean = dragDeltaPx <= -dismissThresholdPx ||
    (dragDeltaPx <= -flickMinDistPx && velocityY <= -flickVelThresholdPx)

/** 底部设置面板与顶部片源面板标题栏专用的拖拽手势修饰符，避免正文滚动/滑块拖动误触关闭。 */
internal val LocalSheetHeaderDrag = compositionLocalOf<Modifier> { Modifier }

/** 暴露给设置子页的两档高度控制（进入深层子页时可自动升至 Large 92% 充裕视野）。 */
internal val LocalSheetDetentControl = compositionLocalOf<SheetDetentControl?> { null }

/** 胶囊面板多入口槽位常量：隔离首页顶栏、首页紧凑栏、片库顶栏、底栏搜索与平板侧轨，彻底杜绝 HorizontalPager 离屏页互踩锚点。 */
internal object CapsuleAnchorSlots {
    const val Default = "default"
    const val HomeHeader = "home-header"
    const val HomeCompact = "home-compact"
    const val LibraryHeader = "library-header"
    const val BottomDock = "bottom-dock"
    const val MomoDock = "momo-dock"
    const val MomoRail = "momo-rail"
    const val MomoPet = "momo-pet"
    const val TabletRail = "tablet-rail"
}

internal data class CapsuleAnchorKey(
    val panel: HomePanel,
    val slot: String,
)

/** 判断胶囊锚点是否真实落在当前可视视口内（过滤 HorizontalPager 两侧离屏页与已滑出视口的触发按钮）。 */
internal fun isCapsuleAnchorVisibleInViewport(rect: Rect, viewport: Size): Boolean {
    if (rect.isEmpty || rect.width <= 0f || rect.height <= 0f) return false
    if (viewport.width <= 0f || viewport.height <= 0f) return true
    val clippedLeft = rect.left.coerceIn(0f, viewport.width)
    val clippedRight = rect.right.coerceIn(0f, viewport.width)
    val clippedTop = rect.top.coerceIn(0f, viewport.height)
    val clippedBottom = rect.bottom.coerceIn(0f, viewport.height)
    val visibleW = (clippedRight - clippedLeft).coerceAtLeast(0f)
    val visibleH = (clippedBottom - clippedTop).coerceAtLeast(0f)
    return visibleW >= rect.width * 0.50f && visibleH >= rect.height * 0.50f
}

@Stable
internal class CapsulePanelState(initial: HomePanel? = null) {
    var active by mutableStateOf(initial)
        private set
    var presented by mutableStateOf(initial)
        internal set
    internal var frame by mutableStateOf(if (initial == null) CapsuleFrame.Closed else CapsuleFrame.Open)
    internal val slotAnchors = mutableStateMapOf<CapsuleAnchorKey, Rect>()
    internal var viewportSize by mutableStateOf(Size.Zero)
        private set
    internal var activeSlot by mutableStateOf<String?>(null)
        internal set
    internal var openMomo by mutableStateOf(false)
        private set
    internal var origin by mutableStateOf<Rect?>(null)
        private set
    internal var compact by mutableStateOf(false)
        private set

    fun updateViewportSize(size: Size) {
        if (size.width > 0f && size.height > 0f) {
            viewportSize = size
        }
    }

    fun recordAnchor(panel: HomePanel, rect: Rect, slot: String = CapsuleAnchorSlots.Default) {
        if (!rect.isEmpty && rect.width > 0f && rect.height > 0f) {
            slotAnchors[CapsuleAnchorKey(panel, slot)] = rect
        }
    }

    fun clearAnchor(panel: HomePanel, slot: String = CapsuleAnchorSlots.Default) {
        slotAnchors.remove(CapsuleAnchorKey(panel, slot))
    }

    /** 仅隐藏真正触发本次展开的那个按钮槽位，避免片库打开设置时误隐首页按钮、或底栏打开搜索时误隐顶栏搜索。 */
    fun isHidingAnchor(panel: HomePanel, slot: String = CapsuleAnchorSlots.Default): Boolean {
        if (presented != panel) return false
        val currentSlot = activeSlot
        return currentSlot == null || currentSlot == slot
    }

    internal fun resolveAnchorFor(panel: HomePanel, preferredSlot: String? = activeSlot): Pair<String, Rect>? {
        if (preferredSlot != null) {
            slotAnchors[CapsuleAnchorKey(panel, preferredSlot)]
                ?.takeIf { isCapsuleAnchorVisibleInViewport(it, viewportSize) }
                ?.let { return preferredSlot to it }
        }
        return slotAnchors.entries
            .firstOrNull { it.key.panel == panel && isCapsuleAnchorVisibleInViewport(it.value, viewportSize) }
            ?.let { it.key.slot to it.value }
    }

    fun open(panel: HomePanel, slot: String? = null) = show(panel, slot = slot, fromCompact = slot == CapsuleAnchorSlots.HomeCompact)
    fun openCompact(panel: HomePanel) = show(panel, slot = CapsuleAnchorSlots.HomeCompact, fromCompact = true)

    private fun show(panel: HomePanel, slot: String?, fromCompact: Boolean) {
        openMomo = slot == CapsuleAnchorSlots.MomoDock || slot == CapsuleAnchorSlots.MomoRail ||
            slot == CapsuleAnchorSlots.MomoPet
        if (presented != panel) frame = CapsuleFrame.Closed
        val resolved = resolveAnchorFor(panel, preferredSlot = slot)
        activeSlot = resolved?.first ?: slot
        // Freeze exact trigger rect in root coordinates before the trigger button yields its slot.
        origin = resolved?.second
        compact = fromCompact || activeSlot == CapsuleAnchorSlots.HomeCompact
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

/** Record the real capsule under its unique slot, keeping its layout slot while the travelling glass replaces only that trigger. */
internal fun Modifier.capsuleAnchor(
    state: CapsulePanelState,
    panel: HomePanel,
    slot: String = CapsuleAnchorSlots.Default,
): Modifier = composed {
    DisposableEffect(state, panel, slot) {
        onDispose { state.clearAnchor(panel, slot) }
    }
    onGloballyPositioned { state.recordAnchor(panel, it.boundsInRoot(), slot) }
        .graphicsLayer { alpha = if (state.isHidingAnchor(panel, slot)) 0f else 1f }
}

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
        modifier.height(Theme.Size.Touch).widthIn(max = 122.dp)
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
            style = Theme.Type.Caption,
            color = Theme.Colors.Secondary,
            maxLines = 1,
            modifier = Modifier.weight(1f, fill = false),
        )
        AppIcon(Theme.IconPaths.ChevronDown, Modifier.size(14.dp), tint = Theme.Colors.Secondary)
    }
}

/**
 * 全局悬浮胶囊变形面板宿主：
 * - 统一承载四类呈现分级（TOP_POPOVER / BOTTOM_SHEET / CENTERED_DIALOG / SEARCH_BAR）；
 * - 保留完整实时 PageBackdrop 3D 液态玻璃折射与单面连续形变，同时彻底消除底部漏缝、键盘顶锚与无档位跳变。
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
    val layoutDirection = LocalLayoutDirection.current
    val feedback = LocalInteractionHaptics.current
    val dismissThresholdPx = with(density) { 132.dp.toPx() }
    val expandThresholdPx = with(density) { 64.dp.toPx() }
    val popoverDismissPx = with(density) { 88.dp.toPx() }
    val flickMinDistancePx = with(density) { 48.dp.toPx() }
    val flickVelocityThresholdPx = with(density) { 880.dp.toPx() }
    val dismissFadeRangePx = with(density) { 260.dp.toPx() }
    val sheetDragOffset = remember { Animatable(0f) }
    val sheetHeightFraction = remember { Animatable(SheetDetent.MEDIUM.heightFraction) }
    var sheetDetent by remember { mutableStateOf(SheetDetent.MEDIUM) }
    var rawDragOffset by remember { mutableFloatStateOf(0f) }
    var lastContainerHeightPx by remember { mutableFloatStateOf(0f) }
    // 全屏根坐标系原点（恒定为 Offset.Zero，绝不因切换不同呈现模式的边距而跳变或错位）。
    var measuredRootOrigin by remember { mutableStateOf(Offset.Zero) }
    val statusTopPx = WindowInsets.statusBars.getTop(density).toFloat()
    val navBottomPx = WindowInsets.navigationBars.getBottom(density).toFloat()
    val safeLeftPx = WindowInsets.safeDrawing.getLeft(density, layoutDirection).toFloat()
    val safeRightPx = WindowInsets.safeDrawing.getRight(density, layoutDirection).toFloat()
    val imeBottomPx = WindowInsets.ime.getBottom(density).toFloat()
    val imeVisible = imeBottomPx > 0f

    val widePanel = LocalWindowLayout.current.isWide
    val activePresentation = state.presented?.let { resolveCapsulePresentationMode(it, widePanel) }
    val horizontalPad = if (activePresentation == CapsulePresentationMode.BOTTOM_SHEET) 6.dp else Theme.Space.Medium

    LaunchedEffect(state.active, reducedMotion) {
        val opening = state.active != null
        if (opening) {
            sheetDetent = SheetDetent.MEDIUM
            sheetHeightFraction.snapTo(SheetDetent.MEDIUM.heightFraction)
        }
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
            sheetDetent = SheetDetent.MEDIUM
            sheetHeightFraction.snapTo(SheetDetent.MEDIUM.heightFraction)
            state.presented = null
            state.activeSlot = null
        } else if (startDrag != 0f) {
            sheetDragOffset.snapTo(0f)
        }
    }
    val panel = state.presented ?: return
    val isActive = state.active == panel
    val presentation = resolveCapsulePresentationMode(panel, widePanel)
    val lastGeometry = remember(panel) { PanelGeometry() }
    val morphGeometry = remember(panel) { LiquidMorphGeometry() }
    val contentLayer = key(panel) { rememberGraphicsLayer() }
    val ready by remember(state, panel) {
        derivedStateOf { state.active == panel && state.frame.growth >= Theme.PanelMotion.ContentReady }
    }
    val bodyVisible by remember(state, panel) {
        derivedStateOf { state.active == panel || state.frame.content > .001f }
    }
    val search = presentation == CapsulePresentationMode.SEARCH_BAR
    val isBottomSheet = presentation == CapsulePresentationMode.BOTTOM_SHEET
    val isTopPopover = presentation == CapsulePresentationMode.TOP_POPOVER
    val panelShape = remember { RoundedCornerShape(Theme.Appearance.PanelRadius) }
    val sheetTopShape = remember {
        RoundedCornerShape(
            topStart = Theme.Appearance.PanelRadius,
            topEnd = Theme.Appearance.PanelRadius,
            bottomStart = 0.dp,
            bottomEnd = 0.dp,
        )
    }
    val dismissInteraction = remember { MutableInteractionSource() }
    val latestOnDismiss by rememberUpdatedState(onDismiss)

    fun animateToDetent(target: SheetDetent, velocityPxPerSec: Float = 0f, haptic: Boolean = false) {
        if (haptic && sheetDetent != target) feedback.detent()
        sheetDetent = target
        val h = lastContainerHeightPx.coerceAtLeast(300f)
        val fractionVelocity = (-velocityPxPerSec / h).coerceIn(-4f, 4f)
        scope.launch {
            sheetDragOffset.animateTo(
                0f,
                if (reducedMotion) snap() else ColorOs17Motion.springSpec(ColorOs17Motion.SheetCollapseResponse, 0f),
            )
        }
        scope.launch {
            sheetHeightFraction.animateTo(
                target.heightFraction,
                if (reducedMotion) snap() else ColorOs17Motion.springSpec(ColorOs17Motion.SheetDetentResponse, 0f),
                initialVelocity = fractionVelocity,
            )
        }
    }

    val detentControl = remember(isBottomSheet, reducedMotion) {
        if (!isBottomSheet) null else SheetDetentControl(
            current = { sheetDetent },
            setDetent = { next -> animateToDetent(next, haptic = true) },
        )
    }

    val bottomSheetDraggable = isActive && isBottomSheet
    val topPopoverDraggable = isActive && isTopPopover

    val bottomSheetDragState = rememberDraggableState { delta ->
        val h = lastContainerHeightPx.coerceAtLeast(300f)
        rawDragOffset += delta
        val baseFraction = sheetDetent.heightFraction
        val desiredFraction = baseFraction - rawDragOffset / h
        scope.launch {
            if (desiredFraction >= SheetDetent.MEDIUM.heightFraction) {
                if (sheetDragOffset.value != 0f) sheetDragOffset.snapTo(0f)
                val clamped = if (desiredFraction <= SheetDetent.LARGE.heightFraction) {
                    desiredFraction
                } else {
                    val over = (desiredFraction - SheetDetent.LARGE.heightFraction) * h
                    SheetDetent.LARGE.heightFraction + AppleMotion.rubberBand(over, h * 0.08f, 0.25f) / h
                }
                sheetHeightFraction.snapTo(clamped)
            } else {
                if (sheetHeightFraction.value != SheetDetent.MEDIUM.heightFraction) {
                    sheetHeightFraction.snapTo(SheetDetent.MEDIUM.heightFraction)
                }
                val belowMediumPx = (SheetDetent.MEDIUM.heightFraction - desiredFraction) * h
                sheetDragOffset.snapTo(belowMediumPx.coerceAtLeast(0f))
            }
        }
    }

    val topPopoverDragState = rememberDraggableState { delta ->
        rawDragOffset += delta
        val display = if (rawDragOffset <= 0f) {
            rawDragOffset
        } else {
            AppleMotion.rubberBand(rawDragOffset, dismissFadeRangePx * 0.22f, 0.28f)
        }
        scope.launch { sheetDragOffset.snapTo(display) }
    }

    // 底部设置面板双向拖拉（上拉升 Large / 下滑降 Medium 或关闭）；顶部片源 Popover 支持上推回锚点收起。
    val headerDragModifier = when {
        bottomSheetDraggable -> Modifier.draggable(
            state = bottomSheetDragState,
            orientation = Orientation.Vertical,
            onDragStarted = {
                val h = lastContainerHeightPx.coerceAtLeast(300f)
                rawDragOffset = (sheetDetent.heightFraction - sheetHeightFraction.value) * h + sheetDragOffset.value
            },
            onDragStopped = { velocity ->
                val outcome = resolveBottomSheetDragOutcome(
                    currentDetent = sheetDetent,
                    dragDeltaPx = rawDragOffset,
                    velocityY = velocity,
                    sheetHeightPx = lastGeometry.bodyHeight.toFloat(),
                    dismissThresholdPx = dismissThresholdPx,
                    expandThresholdPx = expandThresholdPx,
                    flickMinDistPx = flickMinDistancePx,
                    flickVelThresholdPx = flickVelocityThresholdPx,
                )
                rawDragOffset = 0f
                when (outcome) {
                    SheetDragOutcome.DISMISS -> latestOnDismiss()
                    SheetDragOutcome.SNAP_LARGE -> animateToDetent(SheetDetent.LARGE, velocity, haptic = true)
                    SheetDragOutcome.SNAP_MEDIUM -> animateToDetent(SheetDetent.MEDIUM, velocity, haptic = true)
                }
            },
        )
        topPopoverDraggable -> Modifier.draggable(
            state = topPopoverDragState,
            orientation = Orientation.Vertical,
            onDragStarted = { rawDragOffset = sheetDragOffset.value },
            onDragStopped = { velocity ->
                val shouldDismiss = resolveTopPopoverDismiss(
                    dragDeltaPx = rawDragOffset,
                    velocityY = velocity,
                    dismissThresholdPx = popoverDismissPx,
                    flickMinDistPx = flickMinDistancePx,
                    flickVelThresholdPx = flickVelocityThresholdPx,
                )
                rawDragOffset = 0f
                if (shouldDismiss) {
                    latestOnDismiss()
                } else {
                    scope.launch {
                        sheetDragOffset.animateTo(
                            0f,
                            if (reducedMotion) snap() else ColorOs17Motion.springSpec(ColorOs17Motion.SheetCollapseResponse, 0f),
                            initialVelocity = velocity,
                        )
                    }
                }
            },
        )
        else -> Modifier
    }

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
            val dragProgress = if (isTopPopover) {
                (-sheetDragOffset.value).coerceAtLeast(0f) / dismissFadeRangePx
            } else {
                sheetDragOffset.value.coerceAtLeast(0f) / dismissFadeRangePx
            }
            val dragFade = (1f - dragProgress.coerceIn(0f, 0.72f))
            alpha = state.frame.growth.coerceIn(0f, 1f) * dragFade
        }.background(Theme.Appearance.PanelScrim).then(scrimAction))

        // 全屏零边距宿主 Layout：保证与所有页面触发按钮的 boundsInRoot() 处于完全同一像素坐标系，
        // 彻底消除不同呈现模式切换水平边距、系统栏或边缘裁剪导致的任何像素偏移与首尾帧跳位。
        val hostRootModifier = Modifier.fillMaxSize()
            .onGloballyPositioned { measuredRootOrigin = it.localToRoot(Offset.Zero) }

        Layout(
            modifier = hostRootModifier,
            content = {
                LiquidMorphGlassSurface(
                    geometry = morphGeometry,
                    beforeDraw = {
                        state.frame
                        sheetDragOffset.value
                        sheetHeightFraction.value
                    },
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
                        }.then(scroll)
                            .then(if (isBottomSheet) Modifier.navigationBarsPadding() else Modifier)
                            .then(if (ready) Modifier else Modifier.clearAndSetSemantics { }),
                    ) {
                        if (bottomSheetDraggable) {
                            Box(
                                Modifier.fillMaxWidth()
                                    .then(headerDragModifier)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = { detentControl?.toggle() },
                                    )
                                    .semantics {
                                        contentDescription = if (sheetDetent == SheetDetent.MEDIUM) "展开设置面板至全高" else "收起设置面板至半高"
                                        role = Role.Button
                                    }
                                    .padding(top = Theme.Space.Small, bottom = Theme.Space.Tiny),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    Modifier.width(if (sheetDetent == SheetDetent.LARGE) 44.dp else 36.dp)
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                                        .background(Theme.Colors.Muted.copy(alpha = .50f)),
                                )
                            }
                        }
                        Box(Modifier.fillMaxWidth()) {
                            CompositionLocalProvider(
                                LocalSheetHeaderDrag provides headerDragModifier,
                                LocalSheetDetentControl provides detentControl,
                            ) {
                                content(panel, ready)
                            }
                        }
                        if (topPopoverDraggable) {
                            Box(
                                Modifier.fillMaxWidth()
                                    .then(headerDragModifier)
                                    .padding(top = Theme.Space.Tiny, bottom = Theme.Space.Small),
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    Modifier.width(36.dp).height(4.dp)
                                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                                        .background(Theme.Colors.Muted.copy(alpha = .45f)),
                                )
                            }
                        }
                    }
                } else if (bodyVisible) {
                    // Keep the shrinking visuals without retaining the panel's hit targets.
                    Spacer(Modifier.drawBehind { drawLayer(contentLayer) })
                }
                if (search) {
                    Box(
                        Modifier.background(Theme.Colors.Surface.copy(alpha = .78f), RoundedCornerShape(Theme.Radius.Pill)),
                        contentAlignment = Alignment.Center,
                    ) {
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
                        HomePanel.SEARCH -> if (state.openMomo) MomoOrb(Modifier.size(30.dp), animate = false)
                            else AppIcon(Theme.IconPaths.Search)
                        HomePanel.APPEARANCE -> AppIcon(Theme.IconPaths.Settings)
                    }
                }
            },
        ) { measurables, constraints ->
            val rootWidth = constraints.maxWidth
            val rootHeight = constraints.maxHeight
            // 分屏 + 输入法将可用高度压到 0 时直接返回空布局，防止 coerceIn(1, 0) 触发崩溃。
            if (rootWidth <= 0 || rootHeight <= 0) {
                morphGeometry.active = false
                return@Layout layout(rootWidth.coerceAtLeast(0), rootHeight.coerceAtLeast(0)) {}
            }
            val horizontalPadPx = horizontalPad.toPx()
            val smallPadPx = Theme.Space.Small.toPx()
            val slotLeft = (safeLeftPx + horizontalPadPx).coerceIn(0f, rootWidth.toFloat())
            val slotRight = (rootWidth.toFloat() - safeRightPx - horizontalPadPx).coerceAtLeast(slotLeft + 1f)
            val slotTop = (statusTopPx + smallPadPx).coerceIn(0f, rootHeight.toFloat())
            val bottomSystemInset = if (isBottomSheet) imeBottomPx else max(navBottomPx, imeBottomPx)
            val bottomPadPx = if (isBottomSheet) 0f else smallPadPx
            val slotBottom = (rootHeight.toFloat() - bottomSystemInset - bottomPadPx).coerceAtLeast(slotTop + 1f)
            val slotWidth = (slotRight - slotLeft).coerceAtLeast(1f)
            val slotHeight = (slotBottom - slotTop).coerceAtLeast(1f)
            val slotWidthInt = slotWidth.roundToInt().coerceAtLeast(1)
            val slotHeightInt = slotHeight.roundToInt().coerceAtLeast(1)

            lastContainerHeightPx = slotHeight
            val touch = Theme.Size.Touch.toPx()
            // 优先读取本次锁定槽位的实时在屏锚点（支持微调后精准回落），槽位离开视口时平滑回退到打开瞬间冻结的 origin。
            val liveAnchor = state.activeSlot?.let { slot ->
                state.slotAnchors[CapsuleAnchorKey(panel, slot)]
                    ?.takeIf { isCapsuleAnchorVisibleInViewport(it, Size(rootWidth.toFloat(), rootHeight.toFloat())) }
            }
            val source = liveAnchor ?: state.origin ?: state.resolveAnchorFor(panel)?.second
            source?.translate(-measuredRootOrigin)
                ?.takeIf { !it.isEmpty && it.bottom > 0f && it.top < rootHeight && it.right > 0f && it.left < rootWidth }
                ?.let { lastGeometry.anchor = it }
            val anchor = lastGeometry.anchor ?: Rect(slotRight - touch, slotTop, slotRight, slotTop + touch)
            val targetWidth = slotWidthInt.coerceAtMost(Theme.PanelMotion.MaxWidth.roundToPx()).coerceAtLeast(1)
            val targetX = slotLeft + (slotWidth - targetWidth) / 2f
            val barHeight = touch.coerceAtMost(slotHeight)
            val barY = slotTop + resolveSearchBarTopPx(anchor.center.y - slotTop, barHeight, slotHeight, 0f)
            val gap = smallPadPx
            val panelRadius = Theme.Appearance.PanelRadius.toPx()
            val wideMaxPanel = min(Theme.Layout.PanelMaxHeightWide.roundToPx(), (slotHeight * 0.88f).roundToInt()).coerceAtLeast(1)
            val popoverSlot = resolveTopPopoverLayout(
                anchorBottomPx = anchor.bottom - slotTop,
                containerHeightPx = slotHeight,
                gapPx = 10.dp.toPx(),
                maxPanelPx = Theme.Appearance.PanelMaxHeight.toPx(),
                minReadablePx = 220.dp.toPx(),
            )
            val limit = when (presentation) {
                CapsulePresentationMode.SEARCH_BAR -> (slotBottom - barY).roundToInt().coerceIn(1, slotHeightInt)
                CapsulePresentationMode.CENTERED_DIALOG -> wideMaxPanel.coerceIn(1, slotHeightInt)
                CapsulePresentationMode.BOTTOM_SHEET -> resolveBottomSheetHeightPx(
                    containerHeightPx = slotHeight,
                    heightFraction = sheetHeightFraction.value,
                    imeVisible = imeVisible,
                )
                CapsulePresentationMode.TOP_POPOVER -> popoverSlot.maxHeightPx.roundToInt().coerceIn(1, slotHeightInt)
            }
            val body = if (bodyVisible) {
                val bodyConstraints = if (isActive) {
                    if (isBottomSheet) {
                        val minSheet = min(limit, (slotHeight * SheetDetent.MEDIUM.heightFraction * 0.72f).roundToInt().coerceAtLeast(1))
                        Constraints(targetWidth, targetWidth, minSheet, limit)
                    } else {
                        Constraints(targetWidth, targetWidth, 0, limit)
                    }
                } else {
                    Constraints.fixed(targetWidth, lastGeometry.bodyHeight.coerceIn(1, limit))
                }
                measurables[1].measure(bodyConstraints).also { if (isActive) lastGeometry.bodyHeight = it.height }
            } else null
            val bodyHeight = lastGeometry.bodyHeight.coerceIn(1, limit)
            val targetY = when (presentation) {
                CapsulePresentationMode.SEARCH_BAR -> barY
                CapsulePresentationMode.CENTERED_DIALOG -> slotTop + (slotHeight - bodyHeight) / 2f
                CapsulePresentationMode.BOTTOM_SHEET -> (slotBottom - bodyHeight).coerceAtLeast(slotTop)
                CapsulePresentationMode.TOP_POPOVER -> (slotTop + popoverSlot.topPx).coerceAtMost((slotBottom - bodyHeight).coerceAtLeast(slotTop))
            }
            val pose = state.frame
            val settled = pose.growth.coerceIn(0f, 1f)
            val cancelSize = min(barHeight, targetWidth * .35f)
            val fieldWidth = (targetWidth - cancelSize - gap).coerceAtLeast(1f)
            val field = Rect(targetX, barY, targetX + fieldWidth, barY + barHeight)
            val cancelCenter = Offset(targetX + targetWidth - cancelSize / 2f, field.center.y)
            val bottomBleedExtend = if (isBottomSheet && !imeVisible) panelRadius else 0f
            val frame = if (search) {
                val half = cancelSize * pose.cancel * .5f
                val shift = Offset(half, half)
                val searchRadius = resolveSearchCornerRadiusPx(
                    anchor = anchor,
                    barHeightPx = barHeight,
                    dockRadiusPx = Theme.Radius.Dock.toPx(),
                    isBottomDock = state.activeSlot == CapsuleAnchorSlots.BottomDock || state.activeSlot == CapsuleAnchorSlots.MomoDock,
                    growth = settled,
                )
                DropBounds(
                    pose.searchBounds(anchor, field, density.density),
                    Rect(cancelCenter - shift, cancelCenter + shift),
                    searchRadius,
                )
            } else {
                val top = targetY + sheetDragOffset.value
                val target = Rect(targetX, top, targetX + targetWidth, top + bodyHeight + bottomBleedExtend)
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
            // 搜索按钮位于底栏或顶栏，收回途中放大镜图标必须随玻璃胶囊本体同步飞行落位，杜绝与玻璃外壳脱节悬空。
            val iconBounds = surface
            val blur = if (search || reducedMotion) 0f else 3.dp.toPx() * (1f - pose.content)
            layout(rootWidth, rootHeight) {
                glass.place(left, top)
                if (body != null && pose.content > .001f) {
                    if (search) {
                        body.placeWithLayer(targetX.roundToInt(), barY.roundToInt()) {
                            alpha = pose.content
                            translationX = (surface.left - field.left) * .25f
                        }
                    } else {
                        val visibleBottom = surface.bottom - bottomBleedExtend * settled
                        val visibleSurface = Rect(surface.left, surface.top, surface.right, visibleBottom.coerceAtLeast(surface.top + 1f))
                        val scale = DropBounds(visibleSurface, visibleSurface, frame.radius).contentScale(
                            targetWidth.toFloat(),
                            bodyHeight.toFloat(),
                            panelRadius,
                        )
                        val x = visibleSurface.center.x - targetWidth * .5f
                        val y = visibleSurface.center.y - bodyHeight * .5f
                        val dynamicShape = when {
                            settled < 0.99f -> RoundedCornerShape(frame.radius)
                            isBottomSheet -> sheetTopShape
                            else -> panelShape
                        }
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
                    val glyphScale = if (search) {
                        1f + pose.swell * 0.08f
                    } else {
                        1f + 0.12f * (settled / 0.34f).coerceIn(0f, 1f)
                    }
                    val gx = iconBounds.center.x - glyph.width * .5f
                    val gy = iconBounds.center.y - glyph.height * .5f
                    glyph.placeWithLayer(gx.roundToInt(), gy.roundToInt()) {
                        translationX = gx - gx.roundToInt()
                        translationY = gy - gy.roundToInt()
                        scaleX = glyphScale
                        scaleY = glyphScale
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
