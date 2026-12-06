package com.moying.app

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
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.window.Dialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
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
fun IconAction(label: String, path: String, onClick: () -> Unit, tint: Color = Theme.Colors.Text, enabled: Boolean = true, iconOffsetX: Dp = Theme.Space.None) {
    Box(Modifier.size(Theme.Size.Touch).alpha(if (enabled) Theme.Size.FullFraction else Theme.Opacity.DisabledControl).clip(RoundedCornerShape(Theme.Radius.Pill)).hapticClickable(enabled = enabled, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        AppIcon(path, modifier = Modifier.offset(x = iconOffsetX), tint = tint, filled = path == Theme.IconPaths.Play || path == Theme.IconPaths.Next)
    }
}

@Composable
fun ActionButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = true, enabled: Boolean = true) {
    val media = LocalVideoBackdrop.current != null
    Box(modifier.alpha(if (enabled) 1f else .45f).heightIn(min = Theme.Size.Touch).clip(RoundedCornerShape(Theme.Radius.Pill)).background(if (primary) Theme.Colors.Accent else if (media) Theme.Glass.RefractedTint else Theme.Colors.Elevated).hapticClickable(enabled = enabled, onClick = onClick).padding(horizontal = Theme.Space.XLarge, vertical = Theme.Space.Medium), contentAlignment = Alignment.Center) {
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
 * 释放全部纵向视口高度给片单网格、片库与分栏播放舞台，并严格位于系统 safeDrawing 区域内。
 */
@Composable
internal fun TabletNavigationRail(
    selected: String,
    onNavigate: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val destinations = listOf(
        "首页" to Theme.IconPaths.Home,
        "播放" to Theme.IconPaths.Play,
        "片库" to Theme.IconPaths.Library,
    )
    val railShape = RoundedCornerShape(28.dp)
    val itemShape = RoundedCornerShape(20.dp)
    val rimBrush = Brush.verticalGradient(
        listOf(
            Theme.Glass.RimLight,
            Theme.Colors.Border.copy(alpha = 0.42f),
            Theme.Glass.RimBottom,
        ),
    )
    val feedback = LocalInteractionHaptics.current
    AmbientGlassSurface(
        modifier = modifier
            .width(76.dp)
            .appleFloatingShadow(railShape, elevation = 20.dp)
            .border(Theme.Space.Hairline, rimBrush, railShape),
        shape = railShape,
        lightResponse = false,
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
            destinations.forEach { (label, path) ->
                val isSelected = selected == label
                val fill = if (isSelected) {
                    Theme.Colors.AccentSurface.copy(alpha = if (Theme.isDark) 0.86f else 0.94f)
                } else {
                    Color.Transparent
                }
                val contentColor = if (isSelected) Theme.Colors.Accent else Theme.NavGlass.InactiveText
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(60.dp)
                        .clip(itemShape)
                        .background(fill)
                        .then(
                            if (isSelected) {
                                Modifier.border(Theme.Space.Hairline, Theme.Colors.Accent.copy(alpha = 0.42f), itemShape)
                            } else Modifier,
                        )
                        .hapticClickable {
                            if (!isSelected) feedback.detent()
                            onNavigate(label)
                        }
                        .semantics {
                            contentDescription = label
                            role = Role.Tab
                            this.selected = isSelected
                        },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                ) {
                    AppIcon(
                        path,
                        Modifier.size(Theme.BottomTabsGlass.IconSize),
                        tint = contentColor,
                    )
                    AppText(
                        label,
                        style = Theme.Type.Caption.copy(
                            fontSize = Theme.BottomTabsGlass.LabelSize,
                            lineHeight = Theme.BottomTabsGlass.LabelLineHeight,
                        ),
                        color = contentColor,
                        maxLines = 1,
                    )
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
