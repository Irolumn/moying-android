package com.moying.app

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.tanh
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.PathParser
import kotlin.math.roundToInt

internal val LocalPhotoWallpaper = staticCompositionLocalOf { false }

@Composable
fun AppText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = Theme.Type.Body,
    color: Color = style.color,
    maxLines: Int = Int.MAX_VALUE,
    minLines: Int = 1,
) {
    // 视频上的前景保持恒白，浅色主题也不把控制栏文字变成黑色。
    val mediaColor = if (LocalVideoBackdrop.current != null) when (color) {
        Theme.Colors.Text -> Theme.Colors.OnMedia
        Theme.Colors.Secondary, Theme.Colors.Muted -> Theme.Colors.MediaSecondary
        else -> color
    } else color
    BasicText(text = text, modifier = modifier, style = style.copy(color = mediaColor), maxLines = maxLines, minLines = minLines, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun WallpaperText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = Theme.Type.Caption,
    color: Color = style.color,
    maxLines: Int = Int.MAX_VALUE,
    minLines: Int = 1,
) {
    if (!LocalPhotoWallpaper.current) {
        AppText(text, modifier, style, color, maxLines, minLines)
        return
    }
    // 保留主/次/辅助/强调色彩层级，同时叠加 2dp 柔化描影，防止壁纸上副标题与片名融成同一强度。
    val dark = Theme.isDark
    val shadowRadius = with(LocalDensity.current) { 2.dp.toPx() }
    val shadowColor = if (dark) Color.Black.copy(alpha = 0.78f) else Color.White.copy(alpha = 0.90f)
    val baseInk = if (dark) Theme.Colors.OnMedia else Theme.Colors.Text
    val resolvedColor = when (color) {
        Theme.Colors.Secondary -> baseInk.copy(alpha = if (dark) 0.84f else 0.80f)
        Theme.Colors.Muted -> baseInk.copy(alpha = if (dark) 0.72f else 0.68f)
        Theme.Colors.Accent, Theme.Colors.Danger, Theme.Colors.Success, Theme.Colors.Warning -> color
        else -> baseInk
    }
    val contrastStyle = style.copy(
        fontWeight = style.fontWeight ?: if (color == Theme.Colors.Muted) FontWeight.Normal else FontWeight.Medium,
        shadow = Shadow(shadowColor, blurRadius = shadowRadius),
    )
    AppText(text, modifier, contrastStyle, resolvedColor, maxLines, minLines)
}

@Composable
fun AppIcon(pathData: String, modifier: Modifier = Modifier, tint: Color = Theme.Colors.Text, filled: Boolean = false) {
    val path = remember(pathData) { PathParser.createPathFromPathData(pathData)!!.asComposePath() }
    val foreground = if (LocalVideoBackdrop.current != null && tint == Theme.Colors.Text) Theme.Colors.OnMedia else tint
    Canvas(modifier.size(Theme.Size.Icon)) {
        withTransform({ scale(size.width / Theme.Size.IconGrid, size.height / Theme.Size.IconGrid, Offset.Zero) }) {
            if (filled) drawPath(path, foreground)
            else drawPath(path, foreground, style = Stroke(width = Theme.Size.Stroke, cap = StrokeCap.Round))
        }
    }
}

@Composable
fun IconAction(
    label: String,
    path: String,
    onClick: () -> Unit,
    tint: Color = Theme.Colors.Text,
    enabled: Boolean = true,
    iconOffsetX: Dp = Theme.Space.None,
    jelly: Boolean = true,
    jellyTier: JellyPressTier = JellyPressTier.LIGHT,
    cancelOnDrag: Boolean = true,
) {
    val pill = RoundedCornerShape(Theme.Radius.Pill)
    val base = Modifier.size(Theme.Size.Touch)
        .alpha(if (enabled) Theme.Size.FullFraction else Theme.Opacity.DisabledControl)
    val interactive = if (jelly) {
        base.dampedJellyClickable(tier = jellyTier, enabled = enabled, cancelOnDrag = cancelOnDrag, shape = pill, onClick = onClick)
    } else {
        base.clip(pill).hapticClickable(enabled = enabled, pressScale = false, onClick = onClick)
    }
    Box(interactive.semantics {
        contentDescription = label
        role = Role.Button
    }, contentAlignment = Alignment.Center) {
        val shouldFill = path == Theme.IconPaths.Play || path == Theme.IconPaths.Next ||
            (Theme.isAnimeIcons && path == Theme.IconPaths.Pause)
        AppIcon(path, modifier = Modifier.offset(x = iconOffsetX), tint = tint, filled = shouldFill)
    }
}

@Composable
fun ActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    enabled: Boolean = true,
    destructive: Boolean = false,
) {
    val media = LocalVideoBackdrop.current != null
    val hasLiveBackdrop = media || LocalAmbientBackdrop.current != null
    val pill = RoundedCornerShape(Theme.Radius.Pill)
    if (hasLiveBackdrop) {
        val isDark = Theme.isDark
        val accent = if (destructive) Theme.Colors.Danger else Theme.Colors.Accent
        val surfaceWash = when {
            media && !primary -> Color.Transparent
            !primary && isDark -> Theme.Colors.Elevated.copy(alpha = 0.24f)
            !primary -> Color.White.copy(alpha = 0.30f)
            else -> Color.Transparent
        }
        val primaryTintAlpha = if (destructive) 1f else .97f
        val textColor = when {
            primary && destructive -> Theme.Colors.OnDanger
            primary -> Theme.Colors.OnAccent
            media -> Theme.Colors.OnMedia
            else -> Theme.Colors.Text
        }
        GlassSurface(
            modifier = modifier.alpha(if (enabled) 1f else .45f),
            shape = pill,
            tint = if (media) Theme.Glass.VideoGlassTint else Theme.Colors.Surface,
            lightResponse = enabled,
            style = CatalogGlassStyle.OSHIN_CONTROL,
            pressDeformation = enabled,
            pressTier = JellyPressTier.LIGHT,
            shadow = {
                LiquidGlassShadow(
                    radius = if (primary) 14.dp else 10.dp,
                    offset = DpOffset(0.dp, if (primary) 3.dp else 2.dp),
                    color = if (primary) {
                        accent.copy(alpha = if (isDark) 0.32f else 0.22f)
                    } else {
                        Color.Black.copy(alpha = if (isDark || media) 0.28f else 0.13f)
                    },
                )
            },
            innerShadow = {
                if (!primary && !isDark && !media) {
                    LiquidGlassInnerShadow(
                        radius = 4.5.dp,
                        offset = DpOffset(0.dp, 1.5.dp),
                        color = Color.Black.copy(alpha = 0.08f),
                    )
                } else null
            },
            surfaceOverlay = { outline ->
                // 复刻 Kyant0 LiquidButton：主按钮叠加 BlendMode.Hue 色相染色层与高对比主色，次按钮铺轻盈透明光面。
                if (primary) {
                    drawOutline(outline, accent, blendMode = BlendMode.Hue)
                    drawOutline(outline, accent.copy(alpha = primaryTintAlpha))
                } else if (surfaceWash.alpha > 0f) {
                    drawOutline(outline, surfaceWash)
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.fillMaxWidth()
                    .heightIn(min = Theme.Size.Touch)
                    .hapticClickable(enabled = enabled, pressScale = false, onClick = onClick)
                    .semantics { role = Role.Button }
                    .padding(horizontal = Theme.Space.XLarge, vertical = Theme.Space.Medium),
                contentAlignment = Alignment.Center,
            ) {
                AppText(label, style = Theme.Type.Label, color = textColor, maxLines = 2)
            }
        }
        return
    }
    val interaction = rememberGlassTouchInteraction(enabled = enabled, tier = JellyPressTier.LIGHT)
    val reducedMotion = LocalReducedMotion.current
    Box(
        modifier
            .alpha(if (enabled) 1f else .45f)
            .then(if (enabled) Modifier.observeGlassTouch(interaction, cancelOnDrag = true) else Modifier)
            .then(if (enabled && !reducedMotion) Modifier.liquidGlassJelly(interaction, tier = JellyPressTier.LIGHT) else Modifier)
            .heightIn(min = Theme.Size.Touch)
            .clip(pill)
            .background(if (primary) (if (destructive) Theme.Colors.Danger else Theme.Colors.Accent) else Theme.Colors.Elevated)
            .hapticClickableWithTouch(enabled = enabled, touchOwner = interaction, onClick = onClick)
            .semantics { role = Role.Button }
            .padding(horizontal = Theme.Space.XLarge, vertical = Theme.Space.Medium),
        contentAlignment = Alignment.Center,
    ) {
        AppText(label, style = Theme.Type.Label, color = if (primary) (if (destructive) Theme.Colors.OnDanger else Theme.Colors.OnAccent) else Theme.Colors.Text, maxLines = 2)
    }
}

@Composable
fun AssetImage(
    asset: String,
    description: String,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    loadingDeferred: Boolean = false,
    alignment: Alignment = Alignment.Center,
    placeholder: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current.applicationContext
    var requestedSize by remember(asset) { mutableStateOf(IntSize.Zero) }
    var bitmap by remember(asset) { mutableStateOf(PosterLoader.peek(asset)) }
    val imageAlpha = remember(asset) { Animatable(if (bitmap != null) Theme.Size.FullFraction else Theme.Size.EmptyFraction) }
    var revealComplete by remember(asset) { mutableStateOf(bitmap != null) }
    var loadSettled by remember(asset) { mutableStateOf(bitmap != null || asset.isBlank()) }
    val deferNewRequest by rememberUpdatedState(loadingDeferred)
    LaunchedEffect(context, asset, requestedSize) {
        if (requestedSize.width > 0 && requestedSize.height > 0) {
            if (asset.isBlank()) {
                loadSettled = true
            } else {
                val loaded = PosterLoader.load(context, asset, requestedSize.width, requestedSize.height, deferNewRequest)
                if (loaded != null) bitmap = loaded
                loadSettled = true
            }
        }
    }
    // Cache hits appear immediately. A newly arrived image fades in once;
    // later size upgrades reuse the visible image without replaying the fade.
    val reduced = LocalReducedMotion.current
    LaunchedEffect(asset, bitmap != null) {
        if (bitmap != null && !revealComplete) {
            if (reduced) imageAlpha.snapTo(Theme.Size.FullFraction)
            else imageAlpha.animateTo(Theme.Size.FullFraction, AppleMotion.smooth())
            revealComplete = true
        }
    }
    // 输入：布局实际像素；输出：向上分桶的解码尺寸，尺寸轻微变化不会重复请求。
    val measuredModifier = modifier.onSizeChanged { size ->
        val bounded = PosterLoader.requestSize(size.width, size.height)
        if (bounded != requestedSize) requestedSize = bounded
    }
    val shown = bitmap
    // 图像尚在下载/排队或正在淡入时复用同频斜向光扫；加载失败或无地址则安静退回静态兜底，不白耗电。
    val showLoadingShimmer = !revealComplete && (!loadSettled || shown != null)
    // 输入缓存/解码结果；输出同一测量节点，图像到达时只替换内部绘制，避免重新归零尺寸。
    Box(measuredModifier.semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        if (!revealComplete) {
            Box(
                Modifier.matchParentSize()
                    .posterShimmerBackground(active = showLoadingShimmer && placeholder == null, baseFill = Theme.Colors.PosterFallback),
                contentAlignment = Alignment.Center,
            ) {
                if (placeholder != null) placeholder()
                else if (!showLoadingShimmer) {
                    AppIcon(Theme.IconPaths.MediaPlaceholder, modifier = Modifier.size(22.dp), tint = Theme.Colors.Muted.copy(alpha = .32f), filled = false)
                }
            }
        }
        if (shown != null) Image(
            shown,
            contentDescription = null,
            modifier = Modifier.matchParentSize().graphicsLayer { alpha = imageAlpha.value },
            contentScale = contentScale,
            alignment = alignment,
        )
    }
}

@Composable
fun SectionTitle(title: String, subtitle: String? = null, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        AppText(title, style = Theme.Type.Section)
        subtitle?.let { AppText(it, style = Theme.Type.Caption, color = Theme.Colors.Muted) }
    }
}

@Composable
fun BottomNavigation(
    selected: String,
    onNavigate: (String) -> Unit,
    scrollState: ScrollNavigationState? = null,
    linkedPosition: State<Float>? = null,
    onPagerDragStart: () -> Unit = {},
    onPagerDragPosition: (Float) -> Unit = {},
    onPagerDragEnd: (Int, Float) -> Unit = { _, _ -> },
    onPagerDragCancel: () -> Unit = {},
    glassEnabled: Boolean = true,
    pageScrollState: ScrollableState? = null,
    onOpenMomo: (() -> Unit)? = null,
    momoAnchorModifier: Modifier = Modifier,
    onOpenSearch: (() -> Unit)? = null,
    searchAnchorModifier: Modifier = Modifier,
) {
    val destinations = listOf("首页" to Theme.IconPaths.Home, "片库" to Theme.IconPaths.Library)
    // 宽屏下收敛为居中胶囊；手机上与右侧独立液态玻璃搜索圆钮组成 iOS 26 悬浮底栏。
    val isWide = LocalWindowLayout.current.isWide
    val verticalDrag = if (pageScrollState == null) Modifier else {
        val dragState = remember(pageScrollState) {
            object : ScrollableState by pageScrollState {
                // Keep axis arbitration and tab taps during a grid fling.
                override val isScrollInProgress: Boolean get() = false
            }
        }
        val nestedScroll = scrollState?.let { Modifier.nestedScroll(it.connection) } ?: Modifier
        nestedScroll.scrollable(dragState, Orientation.Vertical, reverseDirection = true)
    }
    val selectedIndex = destinations.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val navPillShape = RoundedCornerShape(Theme.Radius.Dock)
    val selectedInk = Theme.Colors.Accent
    val isDarkNav = Theme.isDark
    val lowPowerNav = LocalGlassPerformanceMode.current
    val quietDock = LocalReducedMotion.current
    val dockScale by animateFloatAsState(
        if (!quietDock && pageScrollState?.isScrollInProgress == true) .98f else 1f,
        animationSpec = tween(if (quietDock) 0 else 180), label = "导航收束",
    )
    val dockHorizontalPadding = when {
        onOpenMomo != null -> if (LocalWindowLayout.current.widthDp < 350) 10.dp else 18.dp
        onOpenSearch != null -> 28.dp
        else -> Theme.BottomTabsGlass.SideInset
    }
    Row(
        modifier = Modifier
            .then(if (isWide) Modifier.widthIn(max = Theme.Layout.NavMaxWidth) else Modifier.fillMaxWidth())
            .navigationBarsPadding()
            .graphicsLayer { scaleX = dockScale; scaleY = dockScale }
            .padding(horizontal = dockHorizontalPadding, vertical = Theme.Space.Small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (onOpenMomo != null) 8.dp else 12.dp, Alignment.CenterHorizontally),
    ) {
        val tabsModifier = when {
            isWide -> Modifier.widthIn(min = 216.dp, max = 264.dp).weight(1f, fill = false)
            onOpenSearch != null -> Modifier.weight(1f)
            else -> Modifier.fillMaxWidth()
        }
        NavLiquidGlass(
            selectedIndex,
            destinations.size,
            tabsModifier
                .height(Theme.Size.NavHeight)
                .liquidGlassShadow({ navPillShape }) { defaultLiquidGlassShadow(CatalogGlassStyle.BOTTOM_TABS, isDarkNav, lowPowerNav) }
                .then(verticalDrag),
            scrollState = scrollState,
            onSelected = { index -> destinations.getOrNull(index)?.let { onNavigate(it.first) } },
            linkedPosition = linkedPosition,
            onPagerDragStart = onPagerDragStart,
            onPagerDragPosition = onPagerDragPosition,
            onPagerDragEnd = onPagerDragEnd,
            onPagerDragCancel = onPagerDragCancel,
            glassEnabled = glassEnabled,
        ) { selectionPosition ->
            Row(Modifier.fillMaxSize().padding(Theme.NavGlass.CapsuleInset)) {
                val labelShadowRadius = with(LocalDensity.current) { 1.8.dp.toPx() }
                val labelShadow = androidx.compose.ui.graphics.Shadow(
                    color = if (isDarkNav) Color.Black.copy(alpha = 0.36f) else Color.White.copy(alpha = 0.72f),
                    blurRadius = labelShadowRadius,
                )
                destinations.forEachIndexed { index, (label, path) ->
                    // 连续滑动位置仅在 graphicsLayer 绘制阶段读取，120Hz 拖动胶囊时零标签重组；克制柔光描影兼顾高透折射与 4.5:1 可读性。
                    val labelStyle = Theme.Type.Caption.copy(
                        fontSize = Theme.BottomTabsGlass.LabelSize,
                        lineHeight = Theme.BottomTabsGlass.LabelLineHeight,
                        fontWeight = FontWeight.Medium,
                        shadow = labelShadow,
                    )
                    Column(
                        Modifier.weight(Theme.Size.Weight).fillMaxHeight().clip(RoundedCornerShape(Theme.Radius.Dock))
                            .hapticClickable(pressScale = false) { onNavigate(label) }.clearAndSetSemantics {
                                contentDescription = label
                                role = Role.Tab
                                this.selected = selectedIndex == index
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(Theme.BottomTabsGlass.ContentGap, Alignment.CenterVertically),
                    ) {
                        Box(
                            Modifier.size(Theme.BottomTabsGlass.IconSize).graphicsLayer {
                                val distance = kotlin.math.abs(selectionPosition.value - index)
                                val proximity = (Theme.Size.FullFraction - distance / Theme.NavGlass.IconInfluenceRadius)
                                    .coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                                val iconScale = Theme.NavGlass.IconScaleRest +
                                    (Theme.NavGlass.IconScalePeak - Theme.NavGlass.IconScaleRest) * proximity
                                scaleX = iconScale
                                scaleY = iconScale
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            AppIcon(
                                path,
                                Modifier.fillMaxSize().graphicsLayer {
                                    val distance = kotlin.math.abs(selectionPosition.value - index)
                                    val proximity = (Theme.Size.FullFraction - distance / Theme.NavGlass.IconInfluenceRadius)
                                        .coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                                    alpha = 1f - proximity
                                },
                                tint = Theme.NavGlass.InactiveText,
                            )
                            AppIcon(
                                path,
                                Modifier.fillMaxSize().graphicsLayer {
                                    val distance = kotlin.math.abs(selectionPosition.value - index)
                                    val proximity = (Theme.Size.FullFraction - distance / Theme.NavGlass.IconInfluenceRadius)
                                        .coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                                    alpha = proximity
                                },
                                tint = selectedInk,
                            )
                        }
                        Box(contentAlignment = Alignment.Center) {
                            AppText(
                                label,
                                style = labelStyle,
                                color = Theme.NavGlass.InactiveText,
                                modifier = Modifier.graphicsLayer {
                                    val distance = kotlin.math.abs(selectionPosition.value - index)
                                    val proximity = (Theme.Size.FullFraction - distance / Theme.NavGlass.IconInfluenceRadius)
                                        .coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                                    alpha = 1f - proximity
                                },
                            )
                            AppText(
                                label,
                                style = labelStyle,
                                color = selectedInk,
                                modifier = Modifier.graphicsLayer {
                                    val distance = kotlin.math.abs(selectionPosition.value - index)
                                    val proximity = (Theme.Size.FullFraction - distance / Theme.NavGlass.IconInfluenceRadius)
                                        .coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                                    alpha = proximity
                                },
                            )
                        }
                    }
                }
            }
        }
        if (onOpenMomo != null) {
            FloatingSearchGlassButton(
                onClick = onOpenMomo,
                modifier = momoAnchorModifier,
                scrollState = scrollState,
                glassEnabled = glassEnabled,
                momoName = AiPersonaStore.rememberCurrent().displayName,
            )
        }
        if (onOpenSearch != null) {
            FloatingSearchGlassButton(
                onClick = onOpenSearch,
                modifier = searchAnchorModifier,
                scrollState = scrollState,
                glassEnabled = glassEnabled,
            )
        }
    }
}

/**
 * 平板横竖屏与折叠屏展开态专属左侧悬浮液态玻璃导航轨（对标 iPadOS / visionOS 悬浮胶囊侧轨）：
 * 同步关联 pager 连续位置，支持点击阻尼液滴滑行、纵向跟手拖拽与甩动速度预测切页，底部直达搜索与设置并携带真实变形锚点。
 */
@Composable
internal fun TabletNavigationRail(
    selected: String,
    onNavigate: (String) -> Unit,
    modifier: Modifier = Modifier,
    linkedPosition: State<Float>? = null,
    onPagerDragStart: () -> Unit = {},
    onPagerDragPosition: (Float) -> Unit = {},
    onPagerDragEnd: (Int, Float) -> Unit = { _, _ -> },
    onPagerDragCancel: () -> Unit = {},
    onBrandClick: (() -> Unit)? = null,
    onOpenMomo: (() -> Unit)? = null,
    momoAnchorModifier: Modifier = Modifier,
    onOpenSearch: (() -> Unit)? = null,
    searchAnchorModifier: Modifier = Modifier,
    onOpenSettings: (() -> Unit)? = null,
    settingsAnchorModifier: Modifier = Modifier,
) {
    val destinations = listOf(
        "首页" to Theme.IconPaths.Home,
        "片库" to Theme.IconPaths.Library,
    )
    val itemCount = destinations.size
    val selectedIndex = destinations.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val windowLayout = LocalWindowLayout.current
    val compactRail = windowLayout.useCompactRailSpacing
    val railShape = RoundedCornerShape(28.dp)
    val itemShape = RoundedCornerShape(20.dp)
    val itemHeight = if (compactRail) 52.dp else 60.dp
    val itemGap = if (compactRail) 6.dp else 10.dp
    val railVerticalPad = if (compactRail) 10.dp else 14.dp
    val sectionGap = if (compactRail) 7.dp else 10.dp
    val pitchDp = itemHeight + itemGap
    val feedback = LocalInteractionHaptics.current
    val reducedMotion = LocalReducedMotion.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val selection = remember { Animatable(selectedIndex.toFloat()) }
    val travelPulse = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }
    var dragVelocity by remember { mutableFloatStateOf(0f) }
    var linkedVelocity by remember { mutableFloatStateOf(0f) }
    var dragOvershoot by remember { mutableFloatStateOf(0f) }
    val latestLinkedPosition by rememberUpdatedState(linkedPosition)
    val latestSelected by rememberUpdatedState(selectedIndex)
    val latestOnDragStart by rememberUpdatedState(onPagerDragStart)
    val latestOnDragPosition by rememberUpdatedState(onPagerDragPosition)
    val latestOnDragEnd by rememberUpdatedState(onPagerDragEnd)
    val latestOnDragCancel by rememberUpdatedState(onPagerDragCancel)
    val visualPosition = remember {
        derivedStateOf {
            // 拖动时 1:1 跟手，点击与松手由阻尼弹簧顺滑驱动，不被 Pager 边界锁死。
            val linked = latestLinkedPosition?.value
            val base = if (dragging && linked != null) linked else selection.value
            base + dragOvershoot
        }
    }
    LaunchedEffect(selectedIndex, dragging, reducedMotion) {
        if (!dragging) {
            if (abs(selection.value - selectedIndex.toFloat()) > 0.05f && !reducedMotion) {
                launch {
                    travelPulse.stop()
                    travelPulse.animateTo(0.48f, spring(dampingRatio = 0.72f, stiffness = 520f))
                    travelPulse.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 340f))
                }
            }
            selection.animateTo(
                selectedIndex.toFloat(),
                if (reducedMotion) spring(1f, 1000f) else spring(0.72f, 340f),
            )
        }
    }
    LaunchedEffect(linkedPosition) {
        val position = linkedPosition ?: return@LaunchedEffect
        linkedVelocity = 0f
        var previous = position.value
        var previousAt = SystemClock.uptimeMillis()
        snapshotFlow { position.value }.drop(1).collectLatest { currentPosition ->
            val delta = currentPosition - previous
            val now = SystemClock.uptimeMillis()
            val sample = delta / (now - previousAt).coerceAtLeast(1L) * 1_000f
            val boundedVelocity = sample.coerceIn(-Theme.NavGlass.MaxSwipeVelocity, Theme.NavGlass.MaxSwipeVelocity)
            linkedVelocity += (boundedVelocity - linkedVelocity) * Theme.NavGlass.TetherFollow
            previous = currentPosition
            previousAt = now
            if (dragging) {
                selection.snapTo(currentPosition)
            }
            delay(Theme.BottomTabsGlass.VelocityResetMillis)
            Animatable(linkedVelocity).animateTo(
                0f, spring(Theme.NavGlass.TetherDamping, Theme.NavGlass.TetherStiffness),
            ) { linkedVelocity = this.value }
            linkedVelocity = 0f
        }
    }
    val pitchPx = with(density) { pitchDp.toPx() }.coerceAtLeast(1f)
    val railShadowRadius = with(density) { 2.dp.toPx() }
    val railShadowColor = if (Theme.isDark) Color.Black.copy(alpha = 0.65f) else Color.White.copy(alpha = 0.88f)
    val labelStyle = Theme.Type.Caption.copy(
        fontSize = Theme.BottomTabsGlass.LabelSize,
        lineHeight = Theme.BottomTabsGlass.LabelLineHeight,
        fontWeight = FontWeight.Medium,
        shadow = Shadow(railShadowColor, blurRadius = railShadowRadius),
    )
    val isDarkRail = Theme.isDark
    val lowPowerRail = LocalGlassPerformanceMode.current
    AmbientGlassSurface(
        modifier = modifier
            .width(80.dp)
            .liquidGlassShadow({ railShape }) { defaultLiquidGlassShadow(CatalogGlassStyle.BOTTOM_TABS, isDarkRail, lowPowerRail) }
            .graphicsLayer {
                // 胶囊抵达首尾页签时给侧轨克制的纵向惯性呼吸，避免过度晃动。
                val lastIdx = (itemCount - 1).toFloat()
                val raw = visualPosition.value
                val edgeOver = if (reducedMotion) 0f else (raw - raw.coerceIn(0f, lastIdx))
                val squash = abs(edgeOver).coerceAtMost(0.18f)
                translationY = edgeOver * 5.dp.toPx()
                scaleY = 1f + squash * 0.04f
                scaleX = 1f - squash * 0.025f
            },
        shape = railShape,
        lightResponse = true,
        style = CatalogGlassStyle.BOTTOM_TABS,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = railVerticalPad),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(sectionGap),
        ) {
            Box(
                Modifier.size(if (compactRail) 40.dp else 44.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .then(if (onBrandClick != null) Modifier.hapticClickable(onClick = onBrandClick) else Modifier)
                    .semantics {
                        contentDescription = "墨映，回到首页顶部"
                        role = Role.Button
                    },
                contentAlignment = Alignment.Center,
            ) {
                BrandIcon(Modifier.size(if (compactRail) 26.dp else 30.dp))
            }
            Box(
                Modifier
                    .width(32.dp)
                    .height(Theme.Space.Hairline)
                    .background(Theme.Colors.Border.copy(alpha = 0.55f)),
            )
            // 纵向液态胶囊滑轨区：支持 1:1 上下滑动切换首页/片库，带甩动速度预测、边界阻尼与 0.72/340 干脆回弹。
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(itemHeight * itemCount + itemGap * (itemCount - 1))
                    .pointerInput(itemCount, pitchPx) {
                        var startPos = 0f
                        var startIndex = 0
                        var distance = 0f
                        var lastBounded = 0f
                        var lastMoveAt = 0L
                        var lastDetent = 0
                        var boundarySent = false
                        var dragInProgress = false
                        val tracker = VelocityTracker()
                        fun cancelRailDrag() {
                            if (!dragInProgress) return
                            dragInProgress = false
                            dragging = false
                            dragVelocity = 0f
                            dragOvershoot = 0f
                            latestOnDragCancel()
                        }
                        try {
                            detectVerticalDragGestures(
                                onDragStart = {
                                    dragInProgress = true
                                    dragging = true
                                    latestOnDragStart()
                                    startPos = visualPosition.value.coerceIn(0f, (itemCount - 1).toFloat())
                                    startIndex = startPos.roundToInt().coerceIn(0, itemCount - 1)
                                    distance = 0f
                                    lastBounded = startPos
                                    lastMoveAt = SystemClock.uptimeMillis()
                                    lastDetent = startIndex
                                    boundarySent = false
                                    dragVelocity = 0f
                                    dragOvershoot = 0f
                                    tracker.resetTracking()
                                    tracker.addPosition(lastMoveAt, Offset.Zero)
                                    feedback.tap()
                                    scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                        travelPulse.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 520f))
                                    }
                                },
                                onDragEnd = {
                                    val lastIndex = (itemCount - 1).coerceAtLeast(0)
                                    val trackerVel = tracker.calculateVelocity().y / pitchPx
                                    val velocity = (if (abs(trackerVel) >= 0.08f) trackerVel else dragVelocity)
                                        .coerceIn(-Theme.NavGlass.MaxSwipeVelocity, Theme.NavGlass.MaxSwipeVelocity)
                                    val target = (lastBounded + velocity * Theme.BottomTabsGlass.FlingProjectionSeconds)
                                        .roundToInt().coerceIn(0, lastIndex)
                                    dragInProgress = false
                                    dragging = false
                                    dragVelocity = 0f
                                    scope.launch {
                                        selection.animateTo(
                                            target.toFloat(),
                                            if (reducedMotion) spring(1f, 1000f) else spring(0.72f, 340f),
                                            initialVelocity = velocity,
                                        )
                                    }
                                    scope.launch {
                                        Animatable(dragOvershoot).animateTo(
                                            0f, spring(Theme.NavGlass.TetherDamping, Theme.NavGlass.TetherStiffness),
                                        ) { dragOvershoot = value }
                                    }
                                    scope.launch {
                                        travelPulse.animateTo(0f, spring(dampingRatio = 0.72f, stiffness = 340f))
                                    }
                                    if (target != startIndex) feedback.confirm()
                                    latestOnDragEnd(target, velocity)
                                },
                                onDragCancel = ::cancelRailDrag,
                            ) { change, dragAmount ->
                                change.consume()
                                distance += dragAmount
                                val now = change.uptimeMillis
                                val elapsed = if (lastMoveAt == 0L) 16L else (now - lastMoveAt).coerceAtLeast(1L)
                                lastMoveAt = now
                                val lastIndex = (itemCount - 1).toFloat()
                                val raw = startPos + distance / pitchPx
                                val bounded = raw.coerceIn(0f, lastIndex)
                                lastBounded = bounded
                                val overshoot = raw - bounded
                                dragOvershoot = Theme.NavGlass.SwipeRubber * tanh(overshoot)
                                val vel = (dragAmount / pitchPx / elapsed * 1_000f)
                                    .coerceIn(-Theme.NavGlass.MaxSwipeVelocity, Theme.NavGlass.MaxSwipeVelocity)
                                dragVelocity += (vel - dragVelocity) * Theme.NavGlass.TetherFollow
                                tracker.addPosition(now, Offset(0f, distance))
                                latestOnDragPosition(bounded)
                                val detent = bounded.roundToInt()
                                if (detent != lastDetent) {
                                    feedback.detent()
                                    lastDetent = detent
                                }
                                if (raw !in 0f..lastIndex && !boundarySent) {
                                    feedback.boundary()
                                    boundarySent = true
                                }
                            }
                        } finally {
                            cancelRailDrag()
                        }
                    },
            ) {
                // 实时滑行的液态指示胶囊：随速度纵向微拉、松手顺滑落位。
                val activeFill = Theme.Colors.AccentSurface.copy(alpha = if (Theme.isDark) 0.88f else 0.96f)
                val activeBorder = Theme.Colors.Accent.copy(alpha = if (Theme.isDark) 0.50f else 0.42f)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(itemHeight)
                        .graphicsLayer {
                            val rawPos = visualPosition.value
                            val lastIdx = (itemCount - 1).toFloat()
                            val clamped = rawPos.coerceIn(0f, lastIdx)
                            val over = rawPos - clamped
                            val pos = clamped + 0.30f * tanh(over * 2.2f)
                            val pulse = travelPulse.value.coerceIn(0f, 1.25f)
                            val rawVel = if (dragging) abs(dragVelocity) else maxOf(abs(linkedVelocity), abs(selection.velocity))
                            val velNorm = (rawVel / ((itemCount - 1).coerceAtLeast(1) * Theme.BottomTabsGlass.VelocityDivisor))
                                .coerceIn(0f, 1f)
                            val stretchY = (velNorm * Theme.BottomTabsGlass.VelocityStretchX)
                                .coerceAtMost(Theme.BottomTabsGlass.MaxVelocityDistortion)
                            val squashX = (velNorm * Theme.BottomTabsGlass.VelocitySquashY)
                                .coerceAtMost(Theme.BottomTabsGlass.MaxVelocityDistortion)
                            val swell = if (reducedMotion) 1f else 1f + 0.08f * pulse
                            translationY = pos * pitchPx
                            scaleX = (swell * (1f - squashX)).coerceIn(0.88f, 1.14f)
                            scaleY = (swell / (1f - stretchY)).coerceIn(0.90f, 1.22f)
                        }
                        .clip(itemShape)
                        .background(activeFill)
                        .border(Theme.Space.Hairline, activeBorder, itemShape),
                )
                Column(
                    Modifier.fillMaxSize(),
                    verticalArrangement = Arrangement.spacedBy(itemGap),
                ) {
                    destinations.forEachIndexed { index, (label, path) ->
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(itemHeight)
                                .clip(itemShape)
                                .hapticClickable(pressScale = false) {
                                    if (latestSelected != index) feedback.detent()
                                    onNavigate(label)
                                }
                                .clearAndSetSemantics {
                                    contentDescription = label
                                    role = Role.Tab
                                    this.selected = selectedIndex == index
                                },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                        ) {
                            Box(
                                Modifier
                                    .size(Theme.BottomTabsGlass.IconSize)
                                    .graphicsLayer {
                                        val distance = abs(visualPosition.value - index)
                                        val proximity = (1f - distance / Theme.NavGlass.IconInfluenceRadius).coerceIn(0f, 1f)
                                        val iconScale = Theme.NavGlass.IconScaleRest +
                                            (Theme.NavGlass.IconScalePeak - Theme.NavGlass.IconScaleRest) * proximity
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                AppIcon(
                                    path,
                                    Modifier.fillMaxSize().graphicsLayer {
                                        val distance = abs(visualPosition.value - index)
                                        alpha = 1f - (1f - distance / Theme.NavGlass.IconInfluenceRadius).coerceIn(0f, 1f)
                                    },
                                    tint = Theme.NavGlass.InactiveText,
                                )
                                AppIcon(
                                    path,
                                    Modifier.fillMaxSize().graphicsLayer {
                                        val distance = abs(visualPosition.value - index)
                                        alpha = (1f - distance / Theme.NavGlass.IconInfluenceRadius).coerceIn(0f, 1f)
                                    },
                                    tint = Theme.Colors.Accent,
                                )
                            }
                            Box(contentAlignment = Alignment.Center) {
                                AppText(
                                    label,
                                    style = labelStyle,
                                    color = Theme.NavGlass.InactiveText,
                                    maxLines = 1,
                                    modifier = Modifier.graphicsLayer {
                                        val distance = abs(visualPosition.value - index)
                                        alpha = 1f - (1f - distance / Theme.NavGlass.IconInfluenceRadius).coerceIn(0f, 1f)
                                    },
                                )
                                AppText(
                                    label,
                                    style = labelStyle,
                                    color = Theme.Colors.Accent,
                                    maxLines = 1,
                                    modifier = Modifier.graphicsLayer {
                                        val distance = abs(visualPosition.value - index)
                                        alpha = (1f - distance / Theme.NavGlass.IconInfluenceRadius).coerceIn(0f, 1f)
                                    },
                                )
                            }
                        }
                    }
                }
            }
            if (onOpenSearch != null || onOpenSettings != null) {
                Box(
                    Modifier
                        .width(32.dp)
                        .height(Theme.Space.Hairline)
                        .background(Theme.Colors.Border.copy(alpha = 0.55f)),
                )
                if (onOpenMomo != null && windowLayout.heightDp >= 460) {
                    val name = AiPersonaStore.rememberCurrent().displayName
                    Column(momoAnchorModifier.size(48.dp).clip(itemShape)
                        .hapticClickable { onOpenMomo() }
                        .semantics { contentDescription = "问$name"; role = Role.Button },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        MomoOrb(Modifier.size(29.dp))
                        AppText(name.takeIf { it.length <= 3 } ?: "问 AI", style = Theme.Type.Micro,
                            color = Theme.Colors.Accent, maxLines = 1)
                    }
                }
                onOpenSearch?.let { openSearch ->
                    Box(searchAnchorModifier) {
                        IconAction("搜索影片", Theme.IconPaths.Search, openSearch)
                    }
                }
                onOpenSettings?.let { openSettings ->
                    Box(settingsAnchorModifier) {
                        IconAction("设置", Theme.IconPaths.Settings, openSettings)
                    }
                }
            }
        }
    }
}

/** 输入：播放器进度；输出：Catalog 胶囊滑块，支持片头/片尾区间、书签菱形标记与纵向精调倍速反馈。 */
@Composable
fun SeekBar(
    position: Long,
    duration: Long,
    onSeek: (Long) -> Unit,
    modifier: Modifier = Modifier,
    bufferedPosition: Long = Playback.Start,
    trackOffset: Dp = Theme.Space.None,
    detentFractions: List<Float> = emptyList(),
    markerFractions: List<Float> = emptyList(),
    onPreview: ((Long?) -> Unit)? = null,
    animateFlow: Boolean = false,
    trackMarkers: SeekTrackMarkers = SeekTrackMarkers(),
    onPrecisionChange: ((ScrubPrecision) -> Unit)? = null,
) {
    LiquidSlider(
        position = position,
        duration = duration,
        onSeek = { target ->
            onPreview?.invoke(null)
            onPrecisionChange?.invoke(ScrubPrecision.NORMAL)
            onSeek(target)
        },
        modifier = modifier,
        bufferedPosition = bufferedPosition,
        trackOffset = trackOffset,
        onPreviewChange = onPreview,
        detentFractions = detentFractions,
        markerFractions = markerFractions,
        showTimeBubble = onPreview == null,
        animateFlow = animateFlow,
        trackMarkers = trackMarkers,
        onPrecisionChange = onPrecisionChange,
    )
}

@Composable
fun ThinProgress(position: Long, duration: Long, modifier: Modifier = Modifier) {
    val fraction = if (duration > Playback.Start) (position.toFloat() / duration).coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction) else Theme.Size.EmptyFraction
    ThinProgressFraction(fraction = fraction, modifier = modifier)
}

@Composable
internal fun ThinProgressFraction(fraction: Float, modifier: Modifier = Modifier) {
    val clamped = fraction.coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
    val shape = RoundedCornerShape(Theme.Radius.Pill)
    Box(modifier.fillMaxWidth().height(Theme.Size.ProgressHeight).clip(shape).background(Theme.Colors.Border.copy(alpha = 0.65f))) {
        Box(Modifier.fillMaxWidth(clamped).fillMaxHeight().clip(shape).background(Theme.Colors.Accent))
    }
}

/** 输入：毫秒；输出：不足 1 小时为 MM:SS，满 1 小时为 H:MM:SS。 */
fun formatTime(millis: Long): String {
    val totalSeconds = millis.coerceAtLeast(Playback.Start) / Playback.MillisPerSecond
    val hours = totalSeconds / 3_600L
    val minutes = (totalSeconds % 3_600L) / Playback.SecondsPerMinute
    val seconds = totalSeconds % Playback.SecondsPerMinute
    return if (hours > 0L) "%d:%02d:%02d".format(hours, minutes, seconds)
    else "%02d:%02d".format(minutes, seconds)
}

fun episodeLabel(movie: Movie, episode: Int): String = if (movie.episodeCount == Playback.FirstEpisode) "完整版" else "第${episode}集"

/** 全应用统一的液态玻璃弹簧开关（复用 Kyant0 Catalog LiquidToggle：支持拖拽与点击液滴折射形变）。 */
@Composable
internal fun MoyingSwitch(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
    horizontalPadding: Dp = Theme.Space.Large,
    verticalPadding: Dp = Theme.Space.Medium,
) {
    val feedback = LocalInteractionHaptics.current
    val interactionSource = remember { MutableInteractionSource() }
    Row(
        modifier.fillMaxWidth()
            .alpha(if (enabled) 1f else Theme.Opacity.DisabledControl)
            .toggleable(
                value = checked,
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Switch,
                onValueChange = {
                    feedback.confirm()
                    onCheckedChange(it)
                },
            )
            .heightIn(min = Theme.Size.Touch)
            .padding(horizontal = horizontalPadding, vertical = verticalPadding),
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            AppText(label, style = Theme.Type.Body, color = if (enabled) Theme.Colors.Text else Theme.Colors.Muted)
            if (!subtitle.isNullOrBlank()) {
                AppText(subtitle, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
            }
        }
        LiquidToggle(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
        )
    }
}

/** 统一液态玻璃确认弹窗：主窗口内由 LiquidConfirmDialogOverlay 实时折射背景；独立预览环境自动降级到 Dialog。 */
@Composable
internal fun GlassConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    secondaryNote: String? = null,
    confirmEnabled: Boolean = true,
    destructive: Boolean = isDestructiveConfirmLabel(confirmLabel),
    dismissLabel: String = "取消",
    onDismissButton: (() -> Unit)? = null,
) {
    val host = LocalConfirmDialogHost.current
    if (host != null) {
        val token = remember { Any() }
        val latestDismiss by rememberUpdatedState(onDismiss)
        val latestConfirm by rememberUpdatedState(onConfirm)
        val latestDismissButton by rememberUpdatedState(onDismissButton)
        LaunchedEffect(host, token, title, body, confirmLabel, secondaryNote, confirmEnabled, destructive, dismissLabel) {
            host.show(
                token,
                ConfirmDialogRequest(
                    title = title,
                    body = body,
                    confirmLabel = confirmLabel,
                    onDismiss = { latestDismiss() },
                    onConfirm = { latestConfirm() },
                    secondaryNote = secondaryNote,
                    confirmEnabled = confirmEnabled,
                    destructive = destructive,
                    dismissLabel = dismissLabel,
                    onDismissButton = latestDismissButton?.let { { it() } },
                ),
            )
        }
        DisposableEffect(host, token) {
            onDispose { host.dismiss(token) }
        }
        return
    }
    val shape = RoundedCornerShape(Theme.Appearance.PanelRadius)
    val rim = Brush.verticalGradient(listOf(Theme.Glass.RimLight, Theme.Colors.Border.copy(alpha = .5f), Theme.Glass.RimBottom))
    ColorOs17Dialog(onDismissRequest = onDismiss) { animateDismiss ->
        Box(
            Modifier.fillMaxWidth()
                .appleFloatingShadow(shape, elevation = 24.dp)
                .clip(shape)
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Theme.Colors.Surface.copy(alpha = if (Theme.isDark) .93f else .96f),
                            Theme.Colors.Background.copy(alpha = if (Theme.isDark) .96f else .98f),
                        ),
                    ),
                )
                .border(Theme.Space.Hairline, rim, shape),
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(Theme.Space.XLarge),
                verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
            ) {
                AppText(title, style = Theme.Type.Section)
                AppText(body, style = Theme.Type.Body, color = Theme.Colors.Secondary)
                if (!secondaryNote.isNullOrBlank()) {
                    AppText(secondaryNote, style = Theme.Type.Caption, color = Theme.Colors.Muted)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                    ActionButton(dismissLabel, onDismissButton ?: animateDismiss, Modifier.weight(Theme.Size.Weight), primary = false)
                    ActionButton(
                        confirmLabel,
                        onConfirm,
                        Modifier.weight(Theme.Size.Weight),
                        enabled = confirmEnabled,
                        destructive = destructive,
                    )
                }
            }
        }
    }
}
