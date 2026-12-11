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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
    // The shadow follows only the glyphs, leaving the wallpaper and glass sampling untouched.
    val dark = Theme.isDark
    val shadowRadius = with(LocalDensity.current) { 2.dp.toPx() }
    val shadowColor = if (dark) Color.Black else Color.White
    val contrastStyle = style.copy(
        fontWeight = style.fontWeight ?: FontWeight.Medium,
        shadow = Shadow(shadowColor, blurRadius = shadowRadius),
    )
    AppText(text, modifier, contrastStyle, if (dark) Theme.Colors.OnMedia else Theme.Colors.Text, maxLines, minLines)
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
    Box(interactive.semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        AppIcon(path, modifier = Modifier.offset(x = iconOffsetX), tint = tint, filled = path == Theme.IconPaths.Play || path == Theme.IconPaths.Next)
    }
}

@Composable
fun ActionButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = true, enabled: Boolean = true) {
    val media = LocalVideoBackdrop.current != null
    val pill = RoundedCornerShape(Theme.Radius.Pill)
    if (media && !primary) {
        GlassSurface(
            modifier = modifier.alpha(if (enabled) 1f else .45f)
                .hapticClickable(enabled = enabled, pressScale = false, onClick = onClick),
            shape = pill,
            tint = Theme.Glass.VideoGlassTint,
            lightResponse = enabled,
            style = CatalogGlassStyle.OSHIN_CONTROL,
            pressDeformation = enabled,
            pressTier = JellyPressTier.LIGHT,
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.heightIn(min = Theme.Size.Touch)
                    .padding(horizontal = Theme.Space.XLarge, vertical = Theme.Space.Medium),
                contentAlignment = Alignment.Center,
            ) {
                AppText(label, style = Theme.Type.Label, color = Theme.Colors.OnMedia)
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
            .background(if (primary) Theme.Colors.Accent else Theme.Colors.Elevated)
            .hapticClickableWithTouch(enabled = enabled, touchOwner = interaction, onClick = onClick)
            .padding(horizontal = Theme.Space.XLarge, vertical = Theme.Space.Medium),
        contentAlignment = Alignment.Center,
    ) {
        AppText(label, style = Theme.Type.Label, color = if (primary) Theme.Colors.OnAccent else Theme.Colors.Text)
    }
}

@Composable
fun AssetImage(asset: String, description: String, modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Crop, loadingDeferred: Boolean = false) {
    val context = LocalContext.current.applicationContext
    var requestedSize by remember(asset) { mutableStateOf(IntSize.Zero) }
    var bitmap by remember(asset) { mutableStateOf(PosterLoader.peek(asset)) }
    val imageAlpha = remember(asset) { Animatable(if (bitmap != null) Theme.Size.FullFraction else Theme.Size.EmptyFraction) }
    var revealComplete by remember(asset) { mutableStateOf(bitmap != null) }
    val deferNewRequest by rememberUpdatedState(loadingDeferred)
    LaunchedEffect(context, asset, requestedSize) {
        if (requestedSize.width > 0 && requestedSize.height > 0) {
            PosterLoader.load(context, asset, requestedSize.width, requestedSize.height, deferNewRequest)?.let { bitmap = it }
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
    // 输入缓存/解码结果；输出同一测量节点，图像到达时只替换内部绘制，避免重新归零尺寸。
    Box(measuredModifier.semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        if (!revealComplete) Box(Modifier.matchParentSize().background(Theme.Colors.PosterFallback), contentAlignment = Alignment.Center) {
            AppIcon(Theme.IconPaths.Play, modifier = Modifier.size(Theme.Size.SmallIcon), tint = Theme.Colors.Muted.copy(alpha = .28f), filled = true)
        }
        if (shown != null) Image(shown, contentDescription = null, modifier = Modifier.matchParentSize().graphicsLayer { alpha = imageAlpha.value }, contentScale = contentScale)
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
) {
    val destinations = listOf("首页" to Theme.IconPaths.Home, "播放" to Theme.IconPaths.Play, "片库" to Theme.IconPaths.Library)
    // 宽屏下收敛为居中胶囊；手机上仍铺满可用宽度，保持原触控面积。
    val navWidth = if (LocalWindowLayout.current.isWide) Modifier.widthIn(max = Theme.Layout.NavMaxWidth) else Modifier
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
    NavLiquidGlass(selectedIndex, destinations.size,
        navWidth.fillMaxWidth().padding(horizontal = Theme.BottomTabsGlass.SideInset).navigationBarsPadding()
            .padding(bottom = Theme.Space.Small).height(Theme.Size.NavHeight)
            .appleFloatingShadow(RoundedCornerShape(Theme.Radius.Pill), elevation = 20.dp)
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
        destinations.forEachIndexed { index, (label, path) ->
            // 连续滑动位置仅在 graphicsLayer 绘制阶段读取，120Hz 拖动胶囊时零标签重组。
            val labelStyle = Theme.Type.Caption.copy(
                fontSize = Theme.BottomTabsGlass.LabelSize,
                lineHeight = Theme.BottomTabsGlass.LabelLineHeight,
            )
            Column(Modifier.weight(Theme.Size.Weight).fillMaxHeight().clip(RoundedCornerShape(Theme.Radius.Pill))
                .hapticClickable { onNavigate(label) }.semantics {
                    contentDescription = label
                    role = Role.Tab
                    this.selected = selectedIndex == index
                }, horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(Theme.BottomTabsGlass.ContentGap, Alignment.CenterVertically)) {
                Box(Modifier.size(Theme.BottomTabsGlass.IconSize).graphicsLayer {
                    val distance = kotlin.math.abs(selectionPosition.value - index)
                    val proximity = (Theme.Size.FullFraction - distance / Theme.NavGlass.IconInfluenceRadius)
                        .coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                    val iconScale = Theme.NavGlass.IconScaleRest +
                        (Theme.NavGlass.IconScalePeak - Theme.NavGlass.IconScaleRest) * proximity
                    scaleX = iconScale
                    scaleY = iconScale
                }, contentAlignment = Alignment.Center) {
                    AppIcon(path, Modifier.fillMaxSize().graphicsLayer {
                        val distance = kotlin.math.abs(selectionPosition.value - index)
                        val proximity = (Theme.Size.FullFraction - distance / Theme.NavGlass.IconInfluenceRadius)
                            .coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                        alpha = 1f - proximity
                    }, tint = Theme.NavGlass.InactiveText)
                    AppIcon(path, Modifier.fillMaxSize().graphicsLayer {
                        val distance = kotlin.math.abs(selectionPosition.value - index)
                        val proximity = (Theme.Size.FullFraction - distance / Theme.NavGlass.IconInfluenceRadius)
                            .coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                        alpha = proximity
                    }, tint = Theme.Colors.Accent)
                }
                Box(contentAlignment = Alignment.Center) {
                    AppText(label, style = labelStyle, color = Theme.NavGlass.InactiveText, modifier = Modifier.graphicsLayer {
                        val distance = kotlin.math.abs(selectionPosition.value - index)
                        val proximity = (Theme.Size.FullFraction - distance / Theme.NavGlass.IconInfluenceRadius)
                            .coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                        alpha = 1f - proximity
                    })
                    AppText(label, style = labelStyle, color = Theme.Colors.Accent, modifier = Modifier.graphicsLayer {
                        val distance = kotlin.math.abs(selectionPosition.value - index)
                        val proximity = (Theme.Size.FullFraction - distance / Theme.NavGlass.IconInfluenceRadius)
                            .coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction)
                        alpha = proximity
                    })
                }
            }
        }
      }
    }
}

/**
 * 平板横屏专属左侧悬浮液态玻璃导航栏（对标 iPadOS / visionOS 悬浮胶囊侧轨）：
 * 同步关联 pager 连续位置，支持点击 Q 弹液滴滑行与纵向跟手拖拽无缝切页，与手机底栏体验完全一致。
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
) {
    val destinations = listOf(
        "首页" to Theme.IconPaths.Home,
        "播放" to Theme.IconPaths.Play,
        "片库" to Theme.IconPaths.Library,
    )
    val itemCount = destinations.size
    val selectedIndex = destinations.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val railShape = RoundedCornerShape(28.dp)
    val itemShape = RoundedCornerShape(20.dp)
    val itemHeight = 60.dp
    val itemGap = 10.dp
    val pitchDp = itemHeight + itemGap
    val rimBrush = Brush.verticalGradient(
        listOf(
            Theme.Glass.RimLight,
            Theme.Colors.Border.copy(alpha = 0.42f),
            Theme.Glass.RimBottom,
        ),
    )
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
            // 拖动时 1:1 跟手，点击与松手由独立欠阻尼弹簧驱动，不被 Pager 边界锁死，确保过冲回弹肉眼清晰可见。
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
                    travelPulse.animateTo(0.62f, spring(dampingRatio = 0.72f, stiffness = 620f))
                    travelPulse.animateTo(0f, spring(dampingRatio = 0.66f, stiffness = 280f))
                }
            }
            selection.animateTo(
                selectedIndex.toFloat(),
                if (reducedMotion) spring(1f, 1000f) else spring(Theme.NavGlass.SelectionDamping, Theme.NavGlass.SelectionStiffness),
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
    val labelStyle = Theme.Type.Caption.copy(
        fontSize = Theme.BottomTabsGlass.LabelSize,
        lineHeight = Theme.BottomTabsGlass.LabelLineHeight,
    )
    AmbientGlassSurface(
        modifier = modifier
            .width(76.dp)
            .graphicsLayer {
                // 胶囊抵达首尾页签时给侧轨极克制的纵向惯性呼吸，避免过度晃动。
                val lastIdx = (itemCount - 1).toFloat()
                val raw = visualPosition.value
                val edgeOver = if (reducedMotion) 0f else (raw - raw.coerceIn(0f, lastIdx))
                val squash = abs(edgeOver).coerceAtMost(0.20f)
                translationY = edgeOver * 6.dp.toPx()
                scaleY = 1f + squash * 0.045f
                scaleX = 1f - squash * 0.03f
            }
            .appleFloatingShadow(railShape, elevation = 20.dp)
            .border(Theme.Space.Hairline, rimBrush, railShape),
        shape = railShape,
        lightResponse = true,
        style = CatalogGlassStyle.SCROLL,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            BrandIcon(Modifier.size(30.dp))
            Box(
                Modifier
                    .width(30.dp)
                    .height(Theme.Space.Hairline)
                    .background(Theme.Colors.Border.copy(alpha = 0.55f)),
            )
            // 纵向液态胶囊滑轨区：支持 1:1 上下滑动切换三页，带边界橡皮筋阻尼、速度拉丝与落点 Q 弹回弹。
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
                                        travelPulse.animateTo(1f, spring(dampingRatio = 0.58f, stiffness = 540f))
                                    }
                                },
                                onDragEnd = {
                                    val lastIndex = (itemCount - 1).coerceAtLeast(0)
                                    tracker.addPosition(SystemClock.uptimeMillis(), Offset(0f, distance))
                                    val velocity = (tracker.calculateVelocity().y / pitchPx)
                                        .coerceIn(-Theme.NavGlass.MaxSwipeVelocity, Theme.NavGlass.MaxSwipeVelocity)
                                    val target = (lastBounded + velocity * Theme.BottomTabsGlass.FlingProjectionSeconds)
                                        .roundToInt().coerceIn(0, lastIndex)
                                    dragInProgress = false
                                    dragging = false
                                    dragVelocity = 0f
                                    scope.launch {
                                        Animatable(dragOvershoot).animateTo(
                                            0f, spring(Theme.NavGlass.TetherDamping, Theme.NavGlass.TetherStiffness),
                                        ) { dragOvershoot = value }
                                    }
                                    scope.launch {
                                        travelPulse.animateTo(0f, spring(dampingRatio = 0.46f, stiffness = 260f))
                                    }
                                    if (target != startIndex) feedback.confirm()
                                    latestOnDragEnd(target, velocity)
                                },
                                onDragCancel = ::cancelRailDrag,
                            ) { change, dragAmount ->
                                change.consume()
                                distance += dragAmount
                                val now = SystemClock.uptimeMillis()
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
                                tracker.addPosition(change.uptimeMillis, Offset(0f, distance))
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
                // 实时滑行的液态指示胶囊：随速度纵向拉丝、横向微收，松手带 Q 弹果冻回弹。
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
                                .hapticClickable {
                                    if (latestSelected != index) feedback.detent()
                                    onNavigate(label)
                                }
                                .semantics {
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
        }
    }
}

/** 输入：播放器进度；输出：Catalog 胶囊滑块，支持片头/片尾刻度触感与视觉标记。 */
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
) {
    LiquidSlider(position, duration, onSeek, modifier, bufferedPosition, trackOffset,
        detentFractions = detentFractions, markerFractions = markerFractions, showTimeBubble = true)
}

@Composable
fun ThinProgress(position: Long, duration: Long, modifier: Modifier = Modifier) {
    val fraction = if (duration > Playback.Start) (position.toFloat() / duration).coerceIn(Theme.Size.EmptyFraction, Theme.Size.FullFraction) else Theme.Size.EmptyFraction
    Box(modifier.fillMaxWidth().height(Theme.Size.ProgressHeight).background(Theme.Colors.Border)) {
        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(Theme.Colors.Accent))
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

/** 全应用统一的液态玻璃弹簧开关（替代不同页面风格分裂的手绘开关）。 */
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
    val reduced = LocalReducedMotion.current
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val railColor by animateColorAsState(
        when {
            !enabled -> Theme.Colors.Elevated.copy(alpha = .5f)
            checked -> Theme.Colors.Accent
            else -> Theme.Colors.Elevated
        },
        animationSpec = AppleMotion.colorSmooth(reduced),
        label = "moying-switch-track",
    )
    val thumbOffset = animateDpAsState(
        if (checked) 24.dp else 0.dp,
        if (reduced) AppleMotion.smooth() else AppleMotion.snappy(),
        label = "moying-switch-thumb",
    )
    val thumbPressure = animateFloatAsState(
        if (enabled && pressed && !reduced) 1f else 0f,
        if (pressed) AppleMotion.pressDown() else AppleMotion.bouncy(),
        label = "moying-switch-press",
    )
    val shape = RoundedCornerShape(Theme.Radius.Pill)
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
                    feedback.tap()
                    onCheckedChange(it)
                },
            )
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
        Box(
            Modifier.size(54.dp, 30.dp).clip(shape).background(railColor).padding(3.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            AmbientGlassSurface(
                modifier = Modifier.offset { IntOffset(thumbOffset.value.roundToPx(), 0) }
                    .size(24.dp, 24.dp)
                    .graphicsLayer {
                        scaleX = 1f + .18f * thumbPressure.value
                        scaleY = 1f - .08f * thumbPressure.value
                    },
                shape = shape, lightResponse = false, style = CatalogGlassStyle.SLIDER_THUMB,
                materialProgressProvider = { thumbPressure.value },
            ) {
                Box(
                    Modifier.fillMaxSize().background(
                        Brush.verticalGradient(listOf(Color.White.copy(alpha = .96f), Color(0xD9E4EDFA))),
                    ),
                ) {
                    val switchSkin = Theme.effectiveSliderSkin
                    if (switchSkin != SliderSkin.LIQUID_GLASS) {
                        val emblemTint = if (checked) Theme.Colors.Accent else Theme.Colors.Secondary.copy(alpha = .6f)
                        Canvas(Modifier.fillMaxSize()) {
                            drawSwitchSkinEmblem(switchSkin, emblemTint)
                        }
                    }
                }
            }
        }
    }
}

/** 统一半透明磨砂确认弹窗，带有轻质高光边，消除原生死板实色 Dialog 的视觉割裂。 */
@Composable
internal fun GlassConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    secondaryNote: String? = null,
    confirmEnabled: Boolean = true,
) {
    val shape = RoundedCornerShape(Theme.Appearance.PanelRadius)
    val rim = Brush.verticalGradient(listOf(Theme.Glass.RimLight, Theme.Colors.Border.copy(alpha = .5f), Theme.Glass.RimBottom))
    Dialog(onDismissRequest = onDismiss) {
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
            Column(Modifier.padding(Theme.Space.XLarge), verticalArrangement = Arrangement.spacedBy(Theme.Space.Large)) {
                AppText(title, style = Theme.Type.Section)
                AppText(body, style = Theme.Type.Body, color = Theme.Colors.Secondary)
                if (!secondaryNote.isNullOrBlank()) {
                    AppText(secondaryNote, style = Theme.Type.Caption, color = Theme.Colors.Muted)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                    ActionButton("取消", onDismiss, Modifier.weight(Theme.Size.Weight), primary = false)
                    ActionButton(confirmLabel, onConfirm, Modifier.weight(Theme.Size.Weight), enabled = confirmEnabled)
                }
            }
        }
    }
}
