package com.moying.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

internal data class SlidingPillItem(
    val id: String,
    val label: String,
    val iconPath: String? = null,
)

/** 计算选中标签自动居中滚入视口时的目标像素偏移，保证边缘项轻点即可顺滑居中。 */
internal fun resolveCenteredScrollTarget(
    itemLeftPx: Float,
    itemWidthPx: Float,
    paddingStartPx: Float,
    viewportWidthPx: Int,
    maxScrollPx: Int,
): Int {
    if (viewportWidthPx <= 0 || maxScrollPx <= 0) return 0
    val itemCenter = paddingStartPx + itemLeftPx + itemWidthPx * 0.5f
    return (itemCenter - viewportWidthPx * 0.5f).roundToInt().coerceIn(0, maxScrollPx)
}

/** 水平可滚容器两侧柔和渐隐遮罩：仅在对应方向仍有可滚内容时出现，提示横向可滑动。 */
internal fun Modifier.horizontalScrollEdgeFade(
    scrollState: ScrollState,
    fadeWidth: Dp = 20.dp,
): Modifier = this.then(
    if (scrollState.canScrollBackward || scrollState.canScrollForward) {
        Modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                val fade = fadeWidth.toPx().coerceAtMost(size.width * 0.18f)
                if (fade > 0f) {
                    if (scrollState.canScrollBackward) {
                        drawRect(
                            brush = Brush.horizontalGradient(
                                0f to Color.Transparent,
                                1f to Color.Black,
                                startX = 0f,
                                endX = fade,
                            ),
                            topLeft = Offset.Zero,
                            size = Size(fade, size.height),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                    if (scrollState.canScrollForward) {
                        drawRect(
                            brush = Brush.horizontalGradient(
                                0f to Color.Black,
                                1f to Color.Transparent,
                                startX = size.width - fade,
                                endX = size.width,
                            ),
                            topLeft = Offset(size.width - fade, 0f),
                            size = Size(fade, size.height),
                            blendMode = BlendMode.DstIn,
                        )
                    }
                }
            }
    } else Modifier,
)

/**
 * 首页频道分类栏：
 * - 借鉴 `QWEA0/Liquid-Glass-Android` 与 iOS 26 Segmented Control，采用单枚连续阻尼弹簧滑动的液态玻璃高亮药丸，
 *   自动随文字宽度平滑形变并取消冗余底部下划线；
 * - 选中边缘频道自动平滑居中滚入视野，内容少时紧致包裹不留右侧空洞。
 */
@Composable
internal fun CategoryTabs(
    categories: List<CatalogChannel>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = Theme.Type.Section,
    compactWrap: Boolean = false,
) {
    val items = remember(categories) { categories.map { SlidingPillItem(it.id, it.label) } }
    SlidingGlassPillRow(
        items = items,
        selectedId = selected,
        onSelect = onSelect,
        modifier = modifier,
        textStyle = textStyle,
        compactWrap = compactWrap,
        itemRole = Role.Tab,
        minItemHeight = Theme.Size.Touch,
        minItemWidth = Theme.Size.Touch,
        itemHorizontalPadding = Theme.Space.Medium,
        itemSpacing = Theme.Space.XSmall,
        containerHorizontalPadding = Theme.Space.XSmall,
        containerVerticalPadding = 3.dp,
        pillVerticalInset = 1.dp,
    )
}

/** 通用单排液态玻璃滑动药丸条：用于频道分类栏与多维筛选条件行，在 draw 阶段零重组驱动位移与宽度形变。 */
@Composable
internal fun SlidingGlassPillRow(
    items: List<SlidingPillItem>,
    selectedId: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    textStyle: TextStyle = Theme.Type.Label,
    compactWrap: Boolean = false,
    itemRole: Role = Role.Tab,
    minItemHeight: Dp = Theme.Size.Touch,
    minItemWidth: Dp = 0.dp,
    itemHorizontalPadding: Dp = Theme.Space.Small,
    itemSpacing: Dp = Theme.Space.XSmall,
    containerHorizontalPadding: Dp = Theme.Space.XSmall,
    containerVerticalPadding: Dp = 2.dp,
    pillVerticalInset: Dp = 1.dp,
) {
    if (items.isEmpty()) return
    val bounds = remember(items) { mutableStateMapOf<String, Pair<Float, Float>>() }
    val density = LocalDensity.current
    val reduced = LocalReducedMotion.current
    val scrollState = rememberScrollState()
    var viewportWidth by remember { mutableIntStateOf(0) }
    val pillLeft = remember(items) { Animatable(0f) }
    val pillWidth = remember(items) { Animatable(0f) }
    var pillReady by remember(items) { mutableStateOf(false) }
    var scrollInitialized by remember(items) { mutableStateOf(false) }

    val selectedBounds = bounds[selectedId]
    LaunchedEffect(selectedId, selectedBounds, reduced) {
        val target = selectedBounds ?: return@LaunchedEffect
        if (target.second <= 0f) return@LaunchedEffect
        if (!pillReady || reduced) {
            pillLeft.snapTo(target.first)
            pillWidth.snapTo(target.second)
            pillReady = true
        } else {
            val pillSpec = spring<Float>(dampingRatio = 0.80f, stiffness = 460f)
            launch { pillLeft.animateTo(target.first, pillSpec) }
            launch { pillWidth.animateTo(target.second, pillSpec) }
        }
    }

    val padStartPx = with(density) { containerHorizontalPadding.toPx() }
    LaunchedEffect(selectedId, selectedBounds, viewportWidth, scrollState.maxValue, reduced) {
        val target = selectedBounds ?: return@LaunchedEffect
        if (viewportWidth <= 0) return@LaunchedEffect
        if (scrollState.maxValue <= 0) {
            scrollInitialized = true
            return@LaunchedEffect
        }
        val desiredScroll = resolveCenteredScrollTarget(
            itemLeftPx = target.first,
            itemWidthPx = target.second,
            paddingStartPx = padStartPx,
            viewportWidthPx = viewportWidth,
            maxScrollPx = scrollState.maxValue,
        )
        if (!scrollInitialized || reduced) {
            scrollState.scrollTo(desiredScroll)
            scrollInitialized = true
        } else if (abs(scrollState.value - desiredScroll) > 1) {
            scrollState.animateScrollTo(desiredScroll, AppleMotion.smooth())
        }
    }

    val isDark = Theme.isDark
    val accent = Theme.Colors.Accent
    val accentSurface = Theme.Colors.AccentSurface

    Row(
        (if (compactWrap) modifier else modifier.fillMaxWidth())
            .onSizeChanged { viewportWidth = it.width }
            .horizontalScrollEdgeFade(scrollState)
            .horizontalScroll(scrollState)
            .padding(horizontal = containerHorizontalPadding, vertical = containerVerticalPadding)
            .drawBehind {
                val currentWidth = pillWidth.value
                if (pillReady && currentWidth > 1f) {
                    val currentLeft = pillLeft.value
                    val insetY = pillVerticalInset.toPx()
                    val pillH = (size.height - insetY * 2f).coerceAtLeast(4f)
                    if (Theme.stylePack == AppStylePack.JOURNAL || Theme.stylePack == AppStylePack.CONTACT) {
                        drawRect(accent, Offset(currentLeft + 8.dp.toPx(), insetY + pillH - 2.dp.toPx()),
                            Size((currentWidth - 16.dp.toPx()).coerceAtLeast(1f), 2.dp.toPx()))
                        return@drawBehind
                    }
                    val radius = CornerRadius(if (Theme.stylePack == AppStylePack.ADMISSION) 10.dp.toPx() else pillH * .5f)
                    val topLeft = Offset(currentLeft, insetY)
                    val pillSize = Size(currentWidth, pillH)

                    // 1. 底部柔光浮起投影
                    drawRoundRect(
                        color = if (isDark) accent.copy(alpha = 0.14f) else Color.Black.copy(alpha = 0.06f),
                        topLeft = Offset(currentLeft, insetY + 1.5.dp.toPx()),
                        size = pillSize,
                        cornerRadius = radius,
                    )
                    // 2. 垂直液态玻璃渐变填充
                    val fillBrush = if (isDark) {
                        Brush.verticalGradient(
                            0f to accentSurface.copy(alpha = 0.78f),
                            1f to accent.copy(alpha = 0.24f),
                            startY = insetY,
                            endY = insetY + pillH,
                        )
                    } else {
                        Brush.verticalGradient(
                            0f to Color.White.copy(alpha = 0.92f),
                            1f to accentSurface.copy(alpha = 0.68f),
                            startY = insetY,
                            endY = insetY + pillH,
                        )
                    }
                    drawRoundRect(
                        brush = fillBrush,
                        topLeft = topLeft,
                        size = pillSize,
                        cornerRadius = radius,
                    )
                    // 3. 顶部高光镜面描边 + 底部主题色折射边
                    val rimStroke = 0.85.dp.toPx()
                    val rimBrush = Brush.verticalGradient(
                        0f to Color.White.copy(alpha = if (isDark) 0.36f else 0.88f),
                        0.5f to accent.copy(alpha = if (isDark) 0.26f else 0.22f),
                        1f to accent.copy(alpha = if (isDark) 0.48f else 0.36f),
                        startY = insetY,
                        endY = insetY + pillH,
                    )
                    drawRoundRect(
                        brush = rimBrush,
                        topLeft = Offset(currentLeft + rimStroke * 0.5f, insetY + rimStroke * 0.5f),
                        size = Size((currentWidth - rimStroke).coerceAtLeast(1f), (pillH - rimStroke).coerceAtLeast(1f)),
                        cornerRadius = radius,
                        style = Stroke(width = rimStroke),
                    )
                }
            }
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(itemSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items.forEach { item ->
            val isSelected = item.id == selectedId
            val emphasis by animateFloatAsState(
                targetValue = if (isSelected) 1f else 0f,
                animationSpec = AppleMotion.floatSnappy(reduced),
                label = "sliding-pill-emphasis",
            )
            val pillShape = RoundedCornerShape(Theme.Radius.Pill)
            Box(
                Modifier
                    .heightIn(min = minItemHeight)
                    .widthIn(min = minItemWidth, max = 168.dp)
                    .onGloballyPositioned { coords ->
                        val next = coords.positionInParent().x to coords.size.width.toFloat()
                        val prev = bounds[item.id]
                        if (prev == null || abs(prev.first - next.first) > 0.5f || abs(prev.second - next.second) > 0.5f) {
                            bounds[item.id] = next
                        }
                    }
                    .clip(pillShape)
                    .hapticClickable { onSelect(item.id) }
                    .semantics {
                        role = itemRole
                        this.selected = isSelected
                    }
                    .padding(horizontal = itemHorizontalPadding, vertical = Theme.Space.XSmall),
                contentAlignment = Alignment.Center,
            ) {
                val itemColor = lerp(Theme.Colors.Secondary, accent, emphasis)
                Row(
                    modifier = Modifier.graphicsLayer {
                        val s = 1f + emphasis * 0.02f
                        scaleX = s
                        scaleY = s
                    },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    if (!item.iconPath.isNullOrBlank()) {
                        AppIcon(item.iconPath, Modifier.size(14.dp), tint = itemColor)
                    }
                    AppText(
                        item.label,
                        style = textStyle,
                        color = itemColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}
