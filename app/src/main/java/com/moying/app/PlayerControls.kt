package com.moying.app

import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected as semanticsSelected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs

internal val PlaybackToggleIconOffset = Theme.Size.PlayerIconInset - Theme.Size.PlayerRowShift
internal const val NextIntroWindowMillis = 120_000L
internal const val EpisodeRangeSize = 50

internal data class PendingEpisodeSwitch(
    val targetName: String,
    val episodes: List<Episode>,
    val suggestedNumber: Int,
    val onConfirm: (episodeNumber: Int, inheritPosition: Boolean) -> Unit,
)

internal enum class VideoScaleMode(val label: String) {
    FIT("适应"),
    FILL("铺满"),
    RATIO_16_9("16:9"),
    STRETCH("拉伸");

    fun next(): VideoScaleMode = entries[(ordinal + 1) % entries.size]
}

internal enum class PlayerControlsLayoutMode {
    FULLSCREEN_SINGLE_ROW,
    FULLSCREEN_COMPACT_TWO_ROW,
    PORTRAIT_WIDE_SINGLE_ROW,
    PORTRAIT_TWO_ROW,
}

/** 按全屏态、实际容器宽度与系统字体缩放决定播放控制栏排布，杜绝竖屏全屏时间码被挤压归零。 */
internal fun resolvePlayerControlsLayoutMode(
    fullscreen: Boolean,
    controlsWidthDp: Float,
    fontScale: Float,
): PlayerControlsLayoutMode = when {
    fullscreen && (controlsWidthDp < 520f || fontScale > 1.25f) -> PlayerControlsLayoutMode.FULLSCREEN_COMPACT_TWO_ROW
    fullscreen -> PlayerControlsLayoutMode.FULLSCREEN_SINGLE_ROW
    controlsWidthDp >= 560f && fontScale <= 1.15f -> PlayerControlsLayoutMode.PORTRAIT_WIDE_SINGLE_ROW
    else -> PlayerControlsLayoutMode.PORTRAIT_TWO_ROW
}

/** 水平可滚动控制行双向边缘羽化渐隐（左侧可回滚、右侧可继续滚时自动过渡）。 */
internal fun Modifier.horizontalScrollEdgeFade(scrollState: ScrollState): Modifier {
    val fadeLeft = scrollState.canScrollBackward
    val fadeRight = scrollState.canScrollForward
    if (!fadeLeft && !fadeRight) return this
    return this
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val stops = buildList {
                if (fadeLeft) {
                    add(0f to Color.Transparent)
                    add(0.08f to Color.Black)
                } else {
                    add(0f to Color.Black)
                }
                if (fadeRight) {
                    add(0.90f to Color.Black)
                    add(1f to Color.Transparent)
                } else {
                    add(1f to Color.Black)
                }
            }.toTypedArray()
            drawRect(brush = Brush.horizontalGradient(*stops), blendMode = BlendMode.DstIn)
        }
}

internal fun isNearEpisodeEnd(positionMillis: Long, durationMillis: Long): Boolean =
    positionMillis > 0L && positionMillis < durationMillis &&
        durationMillis - positionMillis <= minOf(NextIntroWindowMillis, durationMillis / 4L)

internal fun formatCacheSize(bytes: Long): String =
    java.lang.String.format(java.util.Locale.ROOT, "%.1f MB", bytes / (1024f * 1024f))

@Composable
internal fun fullscreenBackStartPadding(top: Dp): Dp {
    val controlInset = Theme.Space.Small + Theme.Space.Medium
    val direction = LocalLayoutDirection.current
    val safeStart = WindowInsets.displayCutout.asPaddingValues().calculateStartPadding(direction)
    if (safeStart <= controlInset || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
        return maxOf(controlInset, safeStart)
    }
    val cutout = LocalView.current.rootWindowInsets?.displayCutout ?: return safeStart
    val left = direction == LayoutDirection.Ltr
    val sideCutout = if (left) cutout.boundingRectLeft else cutout.boundingRectRight
    return with(LocalDensity.current) {
        if (!sideCutout.isEmpty && sideCutout.bottom > top.roundToPx() &&
            sideCutout.top < (top + Theme.Size.Touch).roundToPx()) {
            safeStart
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val waterfall = cutout.waterfallInsets
            maxOf(controlInset, (if (left) waterfall.left else waterfall.right).toDp())
        } else controlInset
    }
}

@Composable
internal fun EpisodeRangeTabs(
    ranges: List<List<Episode>>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val onMedia = LocalVideoBackdrop.current != null
    if (ranges.isEmpty()) return
    val selectedRange = selectedIndex.coerceIn(ranges.indices)
    val inactiveBg = if (onMedia) VideoOverlayTokens.CardSurfaceSubtle else Theme.Glass.FieldFill.copy(alpha = .55f)
    val inactiveText = if (onMedia) VideoOverlayTokens.TextSecondary else Theme.Colors.Secondary
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = selectedRange)
    LaunchedEffect(ranges, selectedRange) {
        val layout = listState.layoutInfo
        val fullyVisible = layout.visibleItemsInfo.any {
            it.index == selectedRange && it.offset >= layout.viewportStartOffset &&
                it.offset + it.size <= layout.viewportEndOffset
        }
        if (!fullyVisible) listState.scrollToItem(selectedRange)
    }
    LazyRow(
        modifier = modifier.fillMaxWidth(),
        state = listState,
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        itemsIndexed(ranges) { index, chunk ->
            val first = chunk.firstOrNull()?.number ?: (index * EpisodeRangeSize + 1)
            val last = chunk.lastOrNull()?.number ?: first
            val label = if (first == last) "$first" else "$first–$last"
            val active = index == selectedRange
            Box(
                Modifier.heightIn(min = 36.dp)
                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                    .background(if (active) Theme.Colors.Accent else inactiveBg)
                    .hapticClickable { onSelect(index) }
                    .semantics {
                        role = Role.Tab
                        semanticsSelected = active
                        contentDescription = if (first == last) "第${first}集" else "第${first}集到第${last}集"
                    }
                    .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.XSmall),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    label,
                    style = Theme.Type.NumericLabel.copy(color = if (active) Theme.Colors.OnAccent else inactiveText),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun SleepTimerPanelContent(
    selectedMinutes: Int?,
    activeLabel: String?,
    onSelect: (Int?) -> Unit,
) {
    val options = listOf(
        null to "关闭定时",
        0 to "播完本集自动暂停",
        15 to "15 分钟后暂停",
        30 to "30 分钟后暂停",
        60 to "60 分钟后暂停",
    )
    val onMedia = LocalVideoBackdrop.current != null
    val secondaryColor = if (onMedia) VideoOverlayTokens.TextSecondary else Theme.Colors.Secondary
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Theme.Space.Small),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        if (!activeLabel.isNullOrBlank()) {
            AppText("当前定时：$activeLabel", style = Theme.Type.Caption, color = Theme.Colors.Accent)
        } else {
            AppText("到点后将自动暂停播放并保存当前进度。", style = Theme.Type.Caption, color = secondaryColor)
        }
        options.forEach { (minutes, title) ->
            val active = selectedMinutes == minutes
            PlayerChip(
                text = title,
                onClick = { onSelect(minutes) },
                selected = active,
                glass = !onMedia,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        var customMinutes by rememberSaveable {
            mutableIntStateOf((selectedMinutes?.takeIf { it > 0 && it !in setOf(15, 30, 60) } ?: 45).coerceIn(5, 180))
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
        ) {
            PlayerChip("-5分", { customMinutes = (customMinutes - 5).coerceAtLeast(5) }, glass = !onMedia)
            PlayerChip(
                "自定义 ${customMinutes} 分钟",
                { onSelect(customMinutes) },
                selected = selectedMinutes == customMinutes,
                glass = !onMedia,
                modifier = Modifier.weight(1f),
            )
            PlayerChip("+5分", { customMinutes = (customMinutes + 5).coerceAtMost(180) }, glass = !onMedia)
        }
    }
}

@Composable
internal fun PlaybackControls(
    fullscreen: Boolean,
    playbackKey: String,
    position: Long,
    knownDuration: Long,
    bufferedPosition: Long,
    playing: Boolean,
    canNext: Boolean,
    speed: Float,
    scaleModeLabel: String?,
    sleepTimerLabel: String?,
    detentFractions: List<Float> = emptyList(),
    markerFractions: List<Float> = emptyList(),
    onSeekPreview: (Long?) -> Unit,
    onSeek: (Long) -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onSpeed: () -> Unit,
    onCycleScale: (() -> Unit)?,
    onSleepTimer: (() -> Unit)?,
    onEnterPip: (() -> Unit)?,
    onPanel: (String) -> Unit,
    onToggleFullscreen: () -> Unit,
    modifier: Modifier = Modifier,
    onIntroSettings: (() -> Unit)? = null,
    onSubtitle: (() -> Unit)? = null,
    subtitleActive: Boolean = false,
    onDanmaku: (() -> Unit)? = null,
    onToggleDanmaku: (() -> Unit)? = null,
    danmakuActive: Boolean = false,
    onBookmarks: (() -> Unit)? = null,
    bookmarkCount: Int = 0,
    showSeriesActions: Boolean = true,
    onCast: (() -> Unit)? = null,
    castActive: Boolean = false,
    muted: Boolean = false,
    onToggleMute: (() -> Unit)? = null,
    onMoreSettings: (() -> Unit)? = null,
    animateFlow: Boolean = playing,
    trackMarkers: SeekTrackMarkers = SeekTrackMarkers(),
    onScrubPrecisionChange: ((ScrubPrecision) -> Unit)? = null,
) {
    BoxWithConstraints(
        modifier.fillMaxWidth().padding(
            start = if (fullscreen) Theme.Space.Medium else 10.dp,
            end = if (fullscreen) Theme.Space.Medium else 10.dp,
            top = if (fullscreen) 0.dp else 2.dp,
            bottom = if (fullscreen) 2.dp else 3.dp,
        ),
    ) {
        val controlsWidth = maxWidth
        val layoutMode = resolvePlayerControlsLayoutMode(
            fullscreen = fullscreen,
            controlsWidthDp = controlsWidth.value,
            fontScale = LocalDensity.current.fontScale,
        )
        val wideSingleRow = layoutMode == PlayerControlsLayoutMode.PORTRAIT_WIDE_SINGLE_ROW
        val fullscreenSingleRow = layoutMode == PlayerControlsLayoutMode.FULLSCREEN_SINGLE_ROW
        val fullscreenTwoRow = layoutMode == PlayerControlsLayoutMode.FULLSCREEN_COMPACT_TWO_ROW
        val portraitTwoRow = layoutMode == PlayerControlsLayoutMode.PORTRAIT_TWO_ROW
        val portraitWindowGap = if (controlsWidth >= 340.dp) Theme.Space.Medium else 9.dp
        val clockSpace = 74.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val movePip = onEnterPip != null && (
            (fullscreenTwoRow && controlsWidth < 240.dp + clockSpace) ||
                (portraitTwoRow && controlsWidth < 194.dp + clockSpace)
            )
        val moveMute = fullscreenTwoRow && controlsWidth < 192.dp + clockSpace
        // 横竖全屏共享顺序。高频入口成组放在起点，其他工具继续横滑浏览。
        val toolStrip: @Composable RowScope.() -> Unit = {
            if (fullscreen && showSeriesActions) {
                FullscreenNavigationGroup(onPanel)
                Spacer(Modifier.width(Theme.Space.XSmall))
            }
            val speedChanged = abs(speed - 1f) > 0.01f
            PlayerChip(if (speedChanged) "${speed}×" else "倍速", onSpeed, selected = speedChanged, glass = wideSingleRow)
            onSubtitle?.let { PlayerChip("字幕", it, selected = subtitleActive, glass = wideSingleRow) }
            onDanmaku?.let { PlayerChip("弹幕", it, selected = danmakuActive, glass = wideSingleRow) }
            if (movePip) onEnterPip?.let { PlayerChip("小窗", it) }
            if (moveMute) onToggleMute?.let { PlayerChip(if (muted) "已静音" else "静音", it, selected = muted) }
            onBookmarks?.let {
                PlayerChip(if (bookmarkCount > 0) "书签 $bookmarkCount" else "书签", it, selected = bookmarkCount > 0, glass = wideSingleRow)
            }
            onCast?.let { PlayerChip("投屏", it, selected = castActive, glass = wideSingleRow) }
            onIntroSettings?.let { PlayerChip("片头", it, glass = wideSingleRow) }
            scaleModeLabel?.let { label -> onCycleScale?.let { PlayerChip(label, it, glass = wideSingleRow) } }
            onSleepTimer?.let { PlayerChip(sleepTimerLabel ?: "定时", it, selected = sleepTimerLabel != null, glass = wideSingleRow) }
            if (fullscreenTwoRow) onMoreSettings?.let { PlayerChip("更多", it) }
        }
        Column(Modifier.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth()) {
                key(playbackKey) {
                    SeekBar(
                        position, knownDuration, onSeek,
                        onPreview = onSeekPreview,
                        modifier = Modifier.height(if (fullscreen) Theme.Size.PlayerSeekHeight else 32.dp),
                        bufferedPosition = bufferedPosition,
                        trackOffset = if (fullscreen) 5.dp else Theme.Size.PlayerSeekLowerOffset,
                        detentFractions = detentFractions,
                        markerFractions = markerFractions,
                        animateFlow = animateFlow,
                        trackMarkers = trackMarkers,
                        onPrecisionChange = onScrubPrecisionChange,
                    )
                }
            }
            Row(Modifier.fillMaxWidth().height(Theme.Size.PlayerControlsRow), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(if (fullscreen || wideSingleRow) Theme.Size.Touch else 44.dp)
                        .dampedJellyClickable(tier = JellyPressTier.LIGHT, cancelOnDrag = false, shape = RoundedCornerShape(Theme.Radius.Pill), onClick = onPlayPause)
                        .semantics {
                            role = Role.Button
                            contentDescription = if (playing) "暂停播放" else "开始播放"
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    AnimatedSymbolIcon(
                        pathData = if (playing) Theme.IconPaths.Pause else Theme.IconPaths.Play,
                        modifier = Modifier.offset(x = PlaybackToggleIconOffset),
                        filled = !playing,
                    )
                }
                if (fullscreen || wideSingleRow) {
                    IconAction("下一集", Theme.IconPaths.Next, onNext, enabled = canNext,
                        iconOffsetX = -Theme.Size.PlayerIconInset - Theme.Size.PlayerRowShift, cancelOnDrag = false)
                } else {
                    Box(
                        Modifier.size(44.dp)
                            .alpha(if (canNext) Theme.Size.FullFraction else Theme.Opacity.DisabledControl)
                            .dampedJellyClickable(tier = JellyPressTier.LIGHT, enabled = canNext, cancelOnDrag = false, shape = RoundedCornerShape(Theme.Radius.Pill), onClick = onNext)
                            .semantics {
                                role = Role.Button
                                contentDescription = "下一集"
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        AppIcon(
                            Theme.IconPaths.Next,
                            modifier = Modifier.offset(x = -Theme.Size.PlayerIconInset - Theme.Size.PlayerRowShift),
                            tint = Theme.Colors.Text,
                            filled = true,
                        )
                    }
                }
                PlaybackClock(
                    position,
                    knownDuration,
                    if (fullscreenSingleRow || wideSingleRow) {
                        Modifier.width(134.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.25f))
                    } else Modifier.weight(1f),
                )
                if (fullscreenSingleRow || wideSingleRow) {
                    val chipScroll = rememberScrollState()
                    if (fullscreenSingleRow) Spacer(Modifier.width(Theme.Space.Small))
                    Row(
                        Modifier.weight(1f)
                            .horizontalScrollEdgeFade(chipScroll)
                            .horizontalScroll(chipScroll),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp, if (fullscreenSingleRow) Alignment.End else Alignment.Start),
                        content = toolStrip,
                    )
                    onToggleMute?.let { toggleMute ->
                        IconAction(
                            label = if (muted) "取消静音" else "静音",
                            path = if (muted) Theme.IconPaths.VolumeMute else Theme.IconPaths.Volume,
                            onClick = toggleMute,
                            tint = if (muted) Theme.Colors.Accent else if (fullscreen) Theme.Colors.OnMedia else Theme.Colors.Secondary,
                            cancelOnDrag = false,
                        )
                    }
                    onEnterPip?.let {
                        IconAction("小窗播放", Theme.IconPaths.Pip, it, tint = if (fullscreen) Theme.Colors.OnMedia else Theme.Colors.Secondary, cancelOnDrag = false)
                        Spacer(Modifier.width(Theme.Space.XSmall))
                        Box(
                            Modifier.width(Theme.Space.Hairline)
                                .height(18.dp)
                                .background(Theme.Colors.Border.copy(alpha = 0.65f)),
                        )
                        Spacer(Modifier.width(Theme.Space.XSmall))
                    }
                    IconAction(
                        label = if (fullscreen) "退出全屏" else "全屏播放",
                        path = if (fullscreen) Theme.IconPaths.ExitFullscreen else Theme.IconPaths.Fullscreen,
                        onClick = onToggleFullscreen,
                        cancelOnDrag = false,
                    )
                } else if (fullscreenTwoRow) {
                    // 时码空间不足时把小窗、静音移到第二排，保持退出全屏始终可见。
                    if (!moveMute) onToggleMute?.let { toggleMute ->
                        IconAction(
                            label = if (muted) "取消静音" else "静音",
                            path = if (muted) Theme.IconPaths.VolumeMute else Theme.IconPaths.Volume,
                            onClick = toggleMute,
                            tint = if (muted) Theme.Colors.Accent else Theme.Colors.OnMedia,
                            cancelOnDrag = false,
                        )
                    }
                    if (!movePip) onEnterPip?.let {
                        IconAction("小窗播放", Theme.IconPaths.Pip, it, tint = Theme.Colors.OnMedia, cancelOnDrag = false)
                    }
                    IconAction(
                        label = "退出全屏",
                        path = Theme.IconPaths.ExitFullscreen,
                        onClick = onToggleFullscreen,
                        cancelOnDrag = false,
                    )
                } else {
                    // 竖屏主行右侧将小窗与全屏归组同侧，复用 Kyant0 中空投影 + 柔化定向边光 + 内壁微影，纯色亮底也能自然立起边界。
                    val roundPill = RoundedCornerShape(Theme.Radius.Pill)
                    val isDark = Theme.isDark
                    val roundWash = if (isDark) Color.White.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.24f)
                    val accentColor = Theme.Colors.Accent
                    if (!movePip) onEnterPip?.let { enterPip ->
                        AmbientGlassSurface(
                            Modifier.size(40.dp),
                            shape = roundPill,
                            tint = Theme.Colors.Surface,
                            style = CatalogGlassStyle.OSHIN_CONTROL,
                            pressDeformation = true,
                            pressTier = JellyPressTier.LIGHT,
                            shadow = {
                                LiquidGlassShadow(
                                    radius = 8.dp,
                                    offset = DpOffset(0.dp, 2.dp),
                                    color = Color.Black.copy(alpha = if (isDark) 0.28f else 0.14f),
                                )
                            },
                            surfaceOverlay = { outline -> drawOutline(outline, roundWash) },
                        ) {
                            Box(
                                Modifier.fillMaxSize()
                                    .hapticClickable(pressScale = false, onClick = enterPip)
                                    .semantics { contentDescription = "小窗播放" },
                                contentAlignment = Alignment.Center,
                            ) {
                                AppIcon(Theme.IconPaths.Pip, Modifier.size(20.dp), tint = Theme.Colors.Secondary)
                            }
                        }
                        Spacer(Modifier.width(portraitWindowGap))
                        Box(
                            Modifier.width(Theme.Space.Hairline)
                                .height(18.dp)
                                .background(Theme.Colors.Border.copy(alpha = 0.55f)),
                        )
                        Spacer(Modifier.width(portraitWindowGap))
                    }
                    AmbientGlassSurface(
                        Modifier.size(40.dp),
                        shape = roundPill,
                        tint = lerp(Theme.Colors.Surface, accentColor, if (isDark) 0.16f else 0.10f),
                        style = CatalogGlassStyle.OSHIN_CONTROL,
                        pressDeformation = true,
                        pressTier = JellyPressTier.LIGHT,
                        shadow = {
                            LiquidGlassShadow(
                                radius = 8.dp,
                                offset = DpOffset(0.dp, 2.dp),
                                color = Color.Black.copy(alpha = if (isDark) 0.28f else 0.14f),
                            )
                        },
                        surfaceOverlay = { outline ->
                            drawOutline(outline, roundWash)
                            drawOutline(outline, accentColor.copy(alpha = if (isDark) 0.10f else 0.08f))
                        },
                    ) {
                        Box(
                            Modifier.fillMaxSize()
                                .hapticClickable(pressScale = false, onClick = onToggleFullscreen)
                                .semantics { contentDescription = "全屏播放" },
                            contentAlignment = Alignment.Center,
                        ) {
                            AppIcon(Theme.IconPaths.Fullscreen, Modifier.size(20.dp), tint = Theme.Colors.Text)
                        }
                    }
                }
            }
            if (fullscreenTwoRow) {
                Box(
                    Modifier.fillMaxWidth()
                        .padding(vertical = 3.dp)
                        .height(Theme.Space.Hairline)
                        .background(Color.White.copy(alpha = 0.14f)),
                )
                val compactFullscreenScroll = rememberScrollState()
                Row(
                    Modifier.fillMaxWidth().height(36.dp)
                        .horizontalScrollEdgeFade(compactFullscreenScroll)
                        .horizontalScroll(compactFullscreenScroll),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    content = toolStrip,
                )
            }
            if (portraitTwoRow) {
                Box(
                    Modifier.fillMaxWidth()
                        .padding(vertical = 2.dp)
                        .height(Theme.Space.Hairline)
                        .background(Theme.Colors.Border.copy(alpha = 0.45f)),
                )
                val portraitPillGap = if (controlsWidth >= 380.dp) Theme.Space.Small else 6.dp
                val pillScroll = rememberScrollState()
                Row(
                    Modifier.fillMaxWidth().height(34.dp)
                        .horizontalScrollEdgeFade(pillScroll)
                        .horizontalScroll(pillScroll),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(portraitPillGap),
                ) {
                    val speedSelected = abs(speed - 1f) > 0.01f
                    val speedLabel = if (speedSelected) "${speed}×" else "倍速"
                    PortraitControlPill(
                        text = speedLabel,
                        iconPath = Theme.IconPaths.Speed,
                        selected = speedSelected,
                        onClick = onSpeed,
                        modifier = Modifier.widthIn(min = 64.dp),
                    )
                    onSubtitle?.let { openSubtitle ->
                        PortraitControlPill(
                            text = "字幕",
                            iconPath = Theme.IconPaths.Subtitle,
                            selected = subtitleActive,
                            onClick = openSubtitle,
                            modifier = Modifier.widthIn(min = 62.dp),
                        )
                    }
                    onDanmaku?.let { openDanmaku ->
                        SplitDanmakuControlPill(
                            active = danmakuActive,
                            onToggle = onToggleDanmaku ?: openDanmaku,
                            onSettings = openDanmaku,
                        )
                    }
                    if (movePip) onEnterPip?.let { enterPip ->
                        PortraitControlPill("小窗", Theme.IconPaths.Pip, false, enterPip)
                    }
                    onToggleMute?.let { toggleMute ->
                        PortraitControlPill(
                            text = if (muted) "已静音" else "静音",
                            iconPath = if (muted) Theme.IconPaths.VolumeMute else Theme.IconPaths.Volume,
                            selected = muted,
                            onClick = toggleMute,
                            modifier = Modifier.widthIn(min = 62.dp),
                        )
                    }
                    if (scaleModeLabel != null && onCycleScale != null) {
                        PortraitControlPill(
                            text = scaleModeLabel,
                            iconPath = Theme.IconPaths.AspectRatio,
                            selected = scaleModeLabel != VideoScaleMode.FIT.label,
                            onClick = onCycleScale,
                            modifier = Modifier.widthIn(min = 62.dp),
                        )
                    }
                    onBookmarks?.let { openBookmarks ->
                        PortraitControlPill(
                            text = if (bookmarkCount > 0) "书签 $bookmarkCount" else "书签",
                            iconPath = Theme.IconPaths.Bookmark,
                            selected = bookmarkCount > 0,
                            onClick = openBookmarks,
                            modifier = Modifier.widthIn(min = 64.dp),
                        )
                    }
                    onCast?.let { openCast ->
                        PortraitControlPill(
                            text = "投屏",
                            iconPath = Theme.IconPaths.Cast,
                            selected = castActive,
                            onClick = openCast,
                            modifier = Modifier.widthIn(min = 62.dp),
                        )
                    }
                    onIntroSettings?.let { introSettings ->
                        PortraitControlPill(
                            text = "片头",
                            iconPath = Theme.IconPaths.SkipIntro,
                            selected = false,
                            onClick = introSettings,
                            modifier = Modifier.widthIn(min = 62.dp),
                        )
                    }
                    onSleepTimer?.let { sleepTimer ->
                        PortraitControlPill(
                            text = sleepTimerLabel ?: "定时",
                            iconPath = Theme.IconPaths.History,
                            selected = sleepTimerLabel != null,
                            onClick = sleepTimer,
                            modifier = Modifier.widthIn(min = 62.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FullscreenNavigationGroup(onPanel: (String) -> Unit) {
    val shape = RoundedCornerShape(Theme.Radius.Pill)
    Row(
        Modifier.height(34.dp).clip(shape)
            .background(Color.Black.copy(alpha = .28f))
            .border(Theme.Space.Hairline, VideoOverlayTokens.FieldBorder, shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerChip("选集", { onPanel("选集") })
        Box(Modifier.width(Theme.Space.Hairline).height(14.dp).background(VideoOverlayTokens.FieldBorder))
        PlayerChip("换源", { onPanel("换源") })
    }
}

/** 分段式弹幕胶囊：左半区一键秒切弹幕开关，右半区独立打开弹幕搜索与样式设置面板。 */
@Composable
private fun SplitDanmakuControlPill(
    active: Boolean,
    onToggle: () -> Unit,
    onSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillShape = RoundedCornerShape(Theme.Radius.Pill)
    val isDark = Theme.isDark
    val accent = Theme.Colors.Accent
    val accentSurface = Theme.Colors.AccentSurface
    val glassTint = if (active) accentSurface else Theme.Colors.Surface
    val surfaceWash = when {
        active -> accentSurface.copy(alpha = if (isDark) 0.28f else 0.36f)
        isDark -> Color.White.copy(alpha = 0.05f)
        else -> Color.White.copy(alpha = 0.24f)
    }
    AmbientGlassSurface(
        modifier = modifier.height(34.dp),
        shape = pillShape,
        tint = glassTint,
        style = CatalogGlassStyle.OSHIN_CONTROL,
        pressDeformation = true,
        pressTier = JellyPressTier.LIGHT,
        shadow = {
            LiquidGlassShadow(
                radius = 8.dp,
                offset = DpOffset(0.dp, 2.dp),
                color = if (active) {
                    accent.copy(alpha = if (isDark) 0.24f else 0.18f)
                } else {
                    Color.Black.copy(alpha = if (isDark) 0.28f else 0.14f)
                },
            )
        },
        innerShadow = {
            if (isDark) null else LiquidGlassInnerShadow(
                radius = 4.5.dp,
                offset = DpOffset(0.dp, 1.5.dp),
                color = Color.Black.copy(alpha = 0.09f),
            )
        },
        surfaceOverlay = { outline ->
            if (active) drawOutline(outline, accent, blendMode = BlendMode.Hue)
            drawOutline(outline, surfaceWash)
        },
    ) {
        Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.fillMaxHeight()
                    .hapticClickable(pressScale = false, onClick = onToggle)
                    .semantics { contentDescription = if (active) "关闭弹幕" else "开启弹幕" }
                    .padding(start = 11.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                AppIcon(
                    Theme.IconPaths.Danmaku,
                    Modifier.size(14.dp),
                    tint = if (active) accent else Theme.Colors.Secondary,
                )
                AppText(
                    text = "弹幕",
                    style = Theme.Type.Caption,
                    color = if (active) accent else Theme.Colors.Text,
                    maxLines = 1,
                )
            }
            Box(
                Modifier.width(Theme.Space.Hairline)
                    .height(14.dp)
                    .background((if (active) accent else Theme.Colors.Border).copy(alpha = 0.45f)),
            )
            Box(
                Modifier.fillMaxHeight()
                    .widthIn(min = 36.dp)
                    .hapticClickable(pressScale = false, onClick = onSettings)
                    .semantics { contentDescription = "弹幕设置" }
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                AppIcon(
                    Theme.IconPaths.Settings,
                    Modifier.size(13.dp),
                    tint = if (active) accent else Theme.Colors.Secondary,
                )
            }
        }
    }
}

@Composable
private fun PortraitControlPill(
    text: String,
    iconPath: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillShape = RoundedCornerShape(Theme.Radius.Pill)
    val isDark = Theme.isDark
    val accent = Theme.Colors.Accent
    val accentSurface = Theme.Colors.AccentSurface
    val glassTint = if (selected) accentSurface else Theme.Colors.Surface
    val surfaceWash = when {
        selected -> accentSurface.copy(alpha = if (isDark) 0.28f else 0.36f)
        isDark -> Color.White.copy(alpha = 0.05f)
        else -> Color.White.copy(alpha = 0.24f)
    }
    AmbientGlassSurface(
        modifier = modifier.height(34.dp),
        shape = pillShape,
        tint = glassTint,
        style = CatalogGlassStyle.OSHIN_CONTROL,
        pressDeformation = true,
        pressTier = JellyPressTier.LIGHT,
        shadow = {
            LiquidGlassShadow(
                radius = 8.dp,
                offset = DpOffset(0.dp, 2.dp),
                color = if (selected) {
                    accent.copy(alpha = if (isDark) 0.24f else 0.18f)
                } else {
                    Color.Black.copy(alpha = if (isDark) 0.28f else 0.14f)
                },
            )
        },
        innerShadow = {
            if (isDark) null else LiquidGlassInnerShadow(
                radius = 4.5.dp,
                offset = DpOffset(0.dp, 1.5.dp),
                color = Color.Black.copy(alpha = 0.09f),
            )
        },
        surfaceOverlay = { outline ->
            if (selected) {
                drawOutline(outline, accent, blendMode = BlendMode.Hue)
            }
            drawOutline(outline, surfaceWash)
        },
    ) {
        Row(
            Modifier.fillMaxHeight()
                .hapticClickable(pressScale = false, onClick = onClick)
                .semantics {
                    role = Role.Button
                    if (selected) semanticsSelected = true
                }
                .padding(horizontal = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            AppIcon(
                iconPath,
                Modifier.size(14.dp),
                tint = if (selected) accent else Theme.Colors.Secondary,
            )
            AppText(
                text = text,
                style = Theme.Type.Caption,
                color = if (selected) accent else Theme.Colors.Text,
                maxLines = 1,
            )
        }
    }
}

@Composable
internal fun PlayerChip(
    text: String,
    onClick: () -> Unit,
    selected: Boolean = false,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    jelly: Boolean = true,
    glass: Boolean = false,
) {
    val pill = RoundedCornerShape(Theme.Radius.Pill)
    if (glass) {
        val isDark = Theme.isDark
        val accent = Theme.Colors.Accent
        val accentSurface = Theme.Colors.AccentSurface
        val glassTint = if (selected) accentSurface else Theme.Colors.Surface
        val surfaceWash = when {
            selected -> accentSurface.copy(alpha = if (isDark) 0.26f else 0.34f)
            isDark -> Color.White.copy(alpha = 0.04f)
            else -> Color.White.copy(alpha = 0.22f)
        }
        GlassSurface(
            modifier = modifier.heightIn(min = 36.dp),
            shape = pill,
            tint = glassTint,
            lightResponse = enabled,
            style = CatalogGlassStyle.OSHIN_CONTROL,
            pressDeformation = enabled && jelly,
            pressTier = JellyPressTier.LIGHT,
            shadow = {
                LiquidGlassShadow(
                    radius = 8.dp,
                    offset = DpOffset(0.dp, 2.dp),
                    color = if (selected) {
                        accent.copy(alpha = if (isDark) 0.24f else 0.18f)
                    } else {
                        Color.Black.copy(alpha = if (isDark) 0.28f else 0.14f)
                    },
                )
            },
            innerShadow = {
                if (isDark) null else LiquidGlassInnerShadow(
                    radius = 4.5.dp,
                    offset = DpOffset(0.dp, 1.5.dp),
                    color = Color.Black.copy(alpha = 0.09f),
                )
            },
            surfaceOverlay = { outline ->
                if (selected) {
                    drawOutline(outline, accent, blendMode = BlendMode.Hue)
                }
                drawOutline(outline, surfaceWash)
            },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.heightIn(min = 36.dp)
                    .hapticClickable(enabled = enabled, pressScale = false, onClick = onClick)
                    .semantics {
                        role = Role.Button
                        if (selected) semanticsSelected = true
                    }
                    .padding(horizontal = Theme.Space.Medium),
                contentAlignment = Alignment.Center,
            ) {
                AppText(
                    text,
                    style = Theme.Type.Caption,
                    color = if (selected) accent else if (enabled) Theme.Colors.Text else Theme.Colors.Muted,
                    maxLines = if (enabled) 1 else 2,
                )
            }
        }
        return
    }
    val onMedia = LocalVideoBackdrop.current != null
    val reducedMotion = LocalReducedMotion.current
    val chipTouch = if (jelly) rememberGlassTouchInteraction(enabled = enabled, tier = JellyPressTier.LIGHT) else null
    val selectedFill = if (onMedia) VideoOverlayTokens.SelectedSurface else Theme.Colors.AccentSurface
    Box(
        modifier
            .heightIn(min = Theme.Size.Touch)
            .semantics {
                role = Role.Button
                if (selected) semanticsSelected = true
            }
            .then(if (chipTouch != null && enabled) Modifier.observeGlassTouch(chipTouch, cancelOnDrag = true) else Modifier)
            .then(if (chipTouch != null && enabled && !reducedMotion) Modifier.liquidGlassJelly(chipTouch, tier = JellyPressTier.LIGHT) else Modifier)
            .clip(pill)
            .then(
                if (chipTouch != null) Modifier.hapticClickableWithTouch(enabled = enabled, touchOwner = chipTouch, onClick = onClick)
                else Modifier.hapticClickable(enabled = enabled, pressScale = false, onClick = onClick),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .then(
                    if (selected) Modifier.heightIn(min = 30.dp).clip(pill).background(selectedFill)
                    else Modifier
                )
                .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.XSmall),
            contentAlignment = Alignment.Center,
        ) {
            AppText(
                text,
                style = Theme.Type.Caption,
                color = when {
                    !enabled -> Theme.Colors.Muted
                    onMedia -> VideoOverlayTokens.TextPrimary
                    selected -> Theme.Colors.Accent
                    else -> Theme.Colors.Secondary
                },
                maxLines = if (enabled) 1 else 2,
            )
        }
    }
}

/** 正在缓冲/解析胶囊内的轻量旋转弧形指示器。 */
@Composable
internal fun BufferingGlassSpinner(
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 14.dp,
) {
    val sweepAngle = if (reducedMotion) {
        0f
    } else {
        val transition = rememberInfiniteTransition(label = "buffering-spinner")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "buffering-spinner-angle",
        ).value
    }
    val accent = Theme.Colors.Accent
    val track = Theme.Colors.OnMedia.copy(alpha = 0.24f)
    Canvas(modifier.size(size)) {
        val stroke = Stroke(width = (if (size <= 12.dp) 1.5.dp else 1.8.dp).toPx(), cap = StrokeCap.Round)
        drawCircle(track, style = stroke)
        drawArc(
            color = accent,
            startAngle = sweepAngle,
            sweepAngle = 115f,
            useCenter = false,
            style = stroke,
        )
    }
}

@Composable
internal fun PlayerDetailCaption(text: String, modifier: Modifier = Modifier) {
    if (text.isBlank()) return
    WallpaperText(text, modifier, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
}

@Composable
internal fun PlayerSynopsis(movieId: String, synopsis: String) {
    if (synopsis.isBlank()) return
    var expanded by rememberSaveable(movieId, synopsis) { mutableStateOf(false) }
    var overflows by remember(synopsis) { mutableStateOf(false) }
    val shadow = if (LocalPhotoWallpaper.current) {
        androidx.compose.ui.graphics.Shadow(
            color = if (Theme.isDark) Color(0xCC000000) else Color(0x88FFFFFF),
            offset = androidx.compose.ui.geometry.Offset(0f, 1f),
            blurRadius = 6f,
        )
    } else null
    BasicText(
        text = synopsis,
        style = Theme.Type.Body.copy(color = Theme.Colors.Text.copy(alpha = .88f), shadow = shadow),
        maxLines = if (expanded) Int.MAX_VALUE else 3,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = { layout -> if (!expanded) overflows = layout.didOverflowHeight },
    )
    if (expanded || overflows) {
        AppText(if (expanded) "收起简介" else "展开简介", style = Theme.Type.Caption, color = Theme.Colors.Accent,
            modifier = Modifier.hapticClickable { expanded = !expanded }.padding(vertical = Theme.Space.XSmall))
    }
}

/** 播放器当前解码内核与实测规格徽标胶囊（独立浮于视频右上角时采用真实液态玻璃折射，嵌入全屏玻璃顶栏时采用轻盈内嵌胶囊）。 */
@Composable
internal fun EngineStatusCapsule(
    badge: String,
    glass: Boolean = true,
    specBadge: String? = null,
    highlightSpec: Boolean = false,
) {
    val shape = RoundedCornerShape(Theme.Radius.Pill)
    val dotColor = if (highlightSpec) VideoOverlayTokens.BookmarkMarker else Theme.Colors.Accent
    val specColor = if (highlightSpec) VideoOverlayTokens.BookmarkMarker else Theme.Colors.OnMedia
    val badgeColor = if (glass) Theme.Colors.OnMedia else Theme.Colors.MediaSecondary
    val body: @Composable () -> Unit = {
        Row(
            Modifier.padding(horizontal = if (glass) Theme.Space.Small else Theme.Space.XSmall, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                Modifier.size(5.dp)
                    .clip(shape)
                    .background(dotColor),
            )
            if (!specBadge.isNullOrBlank()) {
                AppText(specBadge, style = Theme.Type.NumericMicro, color = specColor, maxLines = 1)
                AppText("·", style = Theme.Type.Micro, color = Theme.Colors.MediaSecondary, maxLines = 1)
            }
            AppText(badge, style = Theme.Type.Micro, color = badgeColor, maxLines = 1)
        }
    }
    if (glass) {
        GlassSurface(
            shape = shape,
            tint = Theme.Glass.VideoGlassTint,
            lightResponse = false,
            style = CatalogGlassStyle.OSHIN_CONTROL,
            suppressHighlight = true,
        ) { body() }
    } else {
        body()
    }
}

/** 选集与缓存操作解耦：普通态整格专心切集，缓存态整格点击下载/暂停/重试，彻底消除 22dp 误触。 */
@Composable
internal fun EpisodeCacheTile(
    label: String,
    selected: Boolean,
    available: Boolean,
    record: OfflineRecord?,
    downloadMode: Boolean,
    onPlay: () -> Unit,
    onDownloadAction: () -> Unit,
    modifier: Modifier = Modifier,
    progress: EpisodeProgress? = null,
    preloaded: Boolean = false,
) {
    val statusText = when (record?.status) {
        null -> when {
            !available -> "无地址"
            downloadMode -> "点此缓存"
            preloaded && !selected -> "已预载"
            else -> null
        }
        OfflineStatus.QUEUED -> "排队中"
        OfflineStatus.WAITING -> "等 Wi-Fi"
        OfflineStatus.DOWNLOADING -> record.downloadPercent?.let { "$it%" } ?: "下载中"
        OfflineStatus.PAUSED -> "已暂停"
        OfflineStatus.COMPLETED -> "已缓存"
        OfflineStatus.FAILED -> if (downloadMode) "点按重试" else "缓存失败"
    }
    val onMedia = LocalVideoBackdrop.current != null
    val primaryText = if (onMedia) VideoOverlayTokens.TextPrimary else Theme.Colors.Text
    val secondaryText = if (onMedia) VideoOverlayTokens.TextSecondary else Theme.Colors.Secondary
    val mutedText = if (onMedia) VideoOverlayTokens.TextSecondary.copy(alpha = 0.72f) else Theme.Colors.Muted
    val accent = if (onMedia) VideoOverlayTokens.Accent else Theme.Colors.Accent
    val statusColor = when {
        record?.status == OfflineStatus.COMPLETED || record?.status == OfflineStatus.DOWNLOADING -> accent
        record?.status == OfflineStatus.FAILED -> if (onMedia) VideoOverlayTokens.Danger else Theme.Colors.Danger
        preloaded && !selected && !downloadMode && record == null -> Theme.Colors.Success
        else -> mutedText
    }
    val shape = RoundedCornerShape(16.dp)
    val tileBackground = when {
        downloadMode && record?.status == OfflineStatus.COMPLETED -> Theme.Colors.AccentSurface.copy(alpha = if (onMedia) 0.42f else .72f)
        selected && !downloadMode -> if (onMedia) VideoOverlayTokens.SelectedSurface else Theme.Colors.AccentSurface.copy(alpha = .82f)
        onMedia -> VideoOverlayTokens.CardSurfaceSubtle
        else -> Theme.Colors.Surface.copy(alpha = if (Theme.isDark) .24f else .38f)
    }
    val tileBorder = when {
        selected && !downloadMode -> accent.copy(alpha = .84f)
        downloadMode && record != null -> accent.copy(alpha = .50f)
        onMedia -> VideoOverlayTokens.FieldBorder
        else -> Theme.Glass.RimLight
    }
    val tileAction = if (downloadMode) onDownloadAction else onPlay
    val badgeIcon = when {
        record?.status == OfflineStatus.COMPLETED -> Theme.IconPaths.Check
        downloadMode && (record?.status == OfflineStatus.DOWNLOADING || record?.pending == true) -> Theme.IconPaths.Pause
        downloadMode -> Theme.IconPaths.Download
        else -> null
    }
    val tileTouch = rememberGlassTouchInteraction(enabled = available, tier = JellyPressTier.LIGHT)
    val reducedMotion = LocalReducedMotion.current
    Column(
        modifier
            .then(if (available) Modifier.observeGlassTouch(tileTouch, cancelOnDrag = true) else Modifier)
            .then(if (available && !reducedMotion) Modifier.liquidGlassJelly(tileTouch, tier = JellyPressTier.LIGHT) else Modifier)
            .clip(shape)
            .background(tileBackground)
            .border(Theme.Space.Hairline, tileBorder, shape)
            .hapticClickableWithTouch(enabled = available, touchOwner = tileTouch, onClick = tileAction)
            .semantics {
                role = Role.Button
                semanticsSelected = selected && !downloadMode
                stateDescription = when {
                    !available -> "当前线路无播放地址"
                    !downloadMode && selected -> if (record?.status == OfflineStatus.COMPLETED) "当前剧集，已缓存" else "当前剧集"
                    !downloadMode -> if (record?.status == OfflineStatus.COMPLETED) "已缓存，点按播放" else "点按播放"
                    record?.status == OfflineStatus.DOWNLOADING || record?.pending == true -> "点按暂停缓存"
                    record?.status == OfflineStatus.PAUSED -> "点按继续缓存"
                    else -> statusText.orEmpty()
                }
            }
            .padding(horizontal = Theme.Space.Small, vertical = Theme.Space.XSmall),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
            if (selected && !downloadMode) {
                AppIcon(Theme.IconPaths.Play, Modifier.size(12.dp), tint = accent, filled = true)
            } else if (preloaded && !downloadMode && record?.status != OfflineStatus.COMPLETED) {
                Box(
                    Modifier.size(6.dp)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(Theme.Colors.Success),
                )
            }
            AppText(
                label,
                style = Theme.Type.NumericCaption,
                color = if (available) primaryText else mutedText,
                maxLines = Playback.FirstEpisode,
                modifier = Modifier.weight(Theme.Size.Weight),
            )
            if (badgeIcon != null && (!selected || downloadMode)) {
                AppIcon(
                    badgeIcon,
                    Modifier.size(13.dp),
                    tint = if (record?.status == OfflineStatus.COMPLETED || record?.status == OfflineStatus.DOWNLOADING) accent else secondaryText,
                )
            }
        }
        if (!downloadMode && available && progress != null && progress.fraction > 0f) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                AppText(if (progress.watched) "已看完" else formatTime(progress.position),
                    style = Theme.Type.NumericMicro, color = secondaryText, maxLines = 1,
                    modifier = Modifier.weight(1f))
                if (selected && record?.status == OfflineStatus.COMPLETED) {
                    AppIcon(Theme.IconPaths.Check, Modifier.size(12.dp), tint = accent)
                }
            }
            Box(Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp))
                .background(accent.copy(alpha = .16f))) {
                Box(Modifier.fillMaxWidth(if (progress.watched) 1f else progress.fraction)
                    .fillMaxHeight().background(accent))
            }
        } else statusText?.let {
            AppText(it, style = Theme.Type.Micro, color = statusColor, maxLines = Playback.FirstEpisode, modifier = Modifier.fillMaxWidth())
        }
    }
}
