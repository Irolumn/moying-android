package com.moying.app

import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    val inactiveBg = if (onMedia) VideoOverlayTokens.CardSurface else Theme.Glass.FieldFill.copy(alpha = .55f)
    val inactiveText = if (onMedia) VideoOverlayTokens.TextSecondary else Theme.Colors.Secondary
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        ranges.forEachIndexed { index, chunk ->
            val first = chunk.firstOrNull()?.number ?: (index * EpisodeRangeSize + 1)
            val last = chunk.lastOrNull()?.number ?: first
            val label = if (first == last) "$first" else "$first–$last"
            val active = index == selectedIndex
            Box(
                Modifier.heightIn(min = 34.dp)
                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                    .background(if (active) Theme.Colors.AccentSurface else inactiveBg)
                    .hapticClickable { onSelect(index) }
                    .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.XSmall),
                contentAlignment = Alignment.Center,
            ) {
                AppText(label, style = Theme.Type.Caption, color = if (active) Theme.Colors.Accent else inactiveText)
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
    danmakuActive: Boolean = false,
    onBookmarks: (() -> Unit)? = null,
    bookmarkCount: Int = 0,
    onCast: (() -> Unit)? = null,
    castActive: Boolean = false,
) {
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.XSmall)) {
        // 按实际控件容器宽度与字号决定单排还是双排：平板宽容器走单排大间距释放视频高度，手机竖屏走双排布局。
        val controlsWidth = maxWidth
        val wideSingleRow = !fullscreen && controlsWidth >= 560.dp && LocalDensity.current.fontScale <= 1.15f
        val portraitWindowGap = if (controlsWidth >= 340.dp) Theme.Space.Medium else 9.dp
        Column(Modifier.fillMaxWidth()) {
            key(playbackKey) {
                SeekBar(
                    position, knownDuration, onSeek,
                    onPreview = onSeekPreview,
                    modifier = Modifier.height(Theme.Size.PlayerSeekHeight),
                    bufferedPosition = bufferedPosition,
                    trackOffset = Theme.Size.PlayerSeekLowerOffset,
                    detentFractions = detentFractions,
                    markerFractions = markerFractions,
                    animateFlow = playing,
                )
            }
            Row(Modifier.fillMaxWidth().height(Theme.Size.PlayerControlsRow), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(if (fullscreen || wideSingleRow) Theme.Size.Touch else 44.dp)
                        .dampedJellyClickable(tier = JellyPressTier.LIGHT, cancelOnDrag = false, shape = RoundedCornerShape(Theme.Radius.Pill), onClick = onPlayPause)
                        .semantics { contentDescription = if (playing) "暂停播放" else "开始播放" },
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
                            .semantics { contentDescription = "下一集" },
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
                var showRemainingTime by rememberSaveable { mutableStateOf(false) }
                val remainingMillis = (knownDuration - position).coerceAtLeast(0L)
                val totalOrRemaining = if (showRemainingTime && knownDuration > Playback.Start) {
                    "-${formatTime(remainingMillis)}"
                } else {
                    formatTime(knownDuration)
                }
                Box(
                    Modifier.weight(Theme.Size.Weight)
                        .heightIn(min = Theme.Size.Touch)
                        .clip(RoundedCornerShape(Theme.Radius.Control))
                        .hapticClickable { showRemainingTime = !showRemainingTime }
                        .semantics {
                            contentDescription = if (showRemainingTime) {
                                "已播放 ${formatTime(position)}，剩余 ${formatTime(remainingMillis)}，点按切换总时长"
                            } else {
                                "已播放 ${formatTime(position)}，总时长 ${formatTime(knownDuration)}，点按切换剩余时长"
                            }
                        },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    AppText(
                        "${formatTime(position)} / $totalOrRemaining",
                        style = Theme.Type.NumericCaption,
                        color = Theme.Colors.Secondary,
                        maxLines = 1,
                    )
                }
                if (fullscreen || wideSingleRow) {
                    val useGlassPills = !fullscreen && wideSingleRow
                    Row(
                        Modifier.weight(Theme.Size.Weight, fill = false).horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        PlayerChip("${speed}×", onSpeed, selected = abs(speed - 1f) > 0.01f, glass = useGlassPills)
                        onSubtitle?.let { PlayerChip("字幕", it, selected = subtitleActive, glass = useGlassPills) }
                        onDanmaku?.let { PlayerChip("弹幕", it, selected = danmakuActive, glass = useGlassPills) }
                        onBookmarks?.let {
                            PlayerChip(if (bookmarkCount > 0) "书签 $bookmarkCount" else "书签", it, selected = bookmarkCount > 0, glass = useGlassPills)
                        }
                        onCast?.let { PlayerChip("投屏", it, selected = castActive, glass = useGlassPills) }
                        onIntroSettings?.let { PlayerChip("片头", it, glass = useGlassPills) }
                        if (fullscreen) {
                            scaleModeLabel?.let { label -> onCycleScale?.let { PlayerChip(label, it) } }
                            onSleepTimer?.let { PlayerChip(sleepTimerLabel ?: "定时", it, selected = sleepTimerLabel != null) }
                            PlayerChip("选集", { onPanel("选集") })
                            PlayerChip("换源", { onPanel("换源") })
                        } else {
                            onSleepTimer?.let { PlayerChip(sleepTimerLabel ?: "定时", it, selected = sleepTimerLabel != null, glass = useGlassPills) }
                        }
                    }
                    onEnterPip?.let {
                        Spacer(Modifier.width(Theme.Space.XSmall))
                        IconAction("小窗播放", Theme.IconPaths.Pip, it, tint = if (fullscreen) Theme.Colors.OnMedia else Theme.Colors.Secondary, cancelOnDrag = false)
                        Spacer(Modifier.width(Theme.Space.Small))
                        Box(
                            Modifier.width(Theme.Space.Hairline)
                                .height(18.dp)
                                .background(Theme.Colors.Border.copy(alpha = 0.65f)),
                        )
                        Spacer(Modifier.width(Theme.Space.Small))
                    }
                    IconAction(
                        label = if (fullscreen) "退出全屏" else "全屏播放",
                        path = if (fullscreen) Theme.IconPaths.ExitFullscreen else Theme.IconPaths.Fullscreen,
                        onClick = onToggleFullscreen,
                        cancelOnDrag = false,
                    )
                } else {
                    // 竖屏主行右侧将小窗与全屏归组同侧，复用 Kyant0 中空投影 + 柔化定向边光 + 内壁微影，纯色亮底也能自然立起边界。
                    val roundPill = RoundedCornerShape(Theme.Radius.Pill)
                    val isDark = Theme.isDark
                    val roundWash = if (isDark) Color.White.copy(alpha = 0.05f) else Color.White.copy(alpha = 0.24f)
                    val accentColor = Theme.Colors.Accent
                    onEnterPip?.let { enterPip ->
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
            if (!fullscreen && !wideSingleRow) {
                Box(
                    Modifier.fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .height(Theme.Space.Hairline)
                        .background(Theme.Colors.Border.copy(alpha = 0.45f)),
                )
                val portraitPillGap = if (controlsWidth >= 380.dp) Theme.Space.Small else 6.dp
                val pillScroll = rememberScrollState()
                val needsRightFade = pillScroll.canScrollForward
                val pillRowModifier = if (needsRightFade) {
                    Modifier.fillMaxWidth().height(36.dp)
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            drawRect(
                                brush = Brush.horizontalGradient(
                                    0f to Color.Black,
                                    0.88f to Color.Black,
                                    1f to Color.Transparent,
                                ),
                                blendMode = BlendMode.DstIn,
                            )
                        }
                        .horizontalScroll(pillScroll)
                } else {
                    Modifier.fillMaxWidth().height(36.dp).horizontalScroll(pillScroll)
                }
                Row(
                    pillRowModifier,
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
                        PortraitControlPill(
                            text = "弹幕",
                            iconPath = Theme.IconPaths.Danmaku,
                            selected = danmakuActive,
                            onClick = openDanmaku,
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
    val selectedFill = if (onMedia) Theme.Colors.Accent.copy(alpha = 0.24f) else Theme.Colors.AccentSurface
    Box(
        modifier
            .heightIn(min = Theme.Size.Touch)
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
                color = if (selected) Theme.Colors.Accent else if (enabled) (if (onMedia) Theme.Colors.OnMedia else Theme.Colors.Secondary) else Theme.Colors.Muted,
                maxLines = if (enabled) 1 else 2,
            )
        }
    }
}

/** 正在缓冲/解析胶囊内的轻量旋转弧形指示器。 */
@Composable
internal fun BufferingGlassSpinner(reducedMotion: Boolean, modifier: Modifier = Modifier) {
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
    Canvas(modifier.size(14.dp)) {
        val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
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

/** 播放器当前解码内核徽标胶囊（独立浮于视频右上角时采用真实液态玻璃折射，嵌入全屏玻璃顶栏时采用轻盈内嵌胶囊）。 */
@Composable
internal fun EngineStatusCapsule(badge: String, glass: Boolean = true) {
    val shape = RoundedCornerShape(Theme.Radius.Pill)
    val body: @Composable () -> Unit = {
        Row(
            Modifier.padding(horizontal = Theme.Space.Small, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                Modifier.size(5.dp)
                    .clip(shape)
                    .background(Theme.Colors.Accent),
            )
            AppText(badge, style = Theme.Type.Micro, color = Theme.Colors.OnMedia, maxLines = 1)
        }
    }
    if (glass) {
        GlassSurface(
            shape = shape,
            tint = Theme.Glass.VideoGlassTint,
            lightResponse = false,
            style = CatalogGlassStyle.OSHIN_CONTROL,
        ) { body() }
    } else {
        Row(
            Modifier.padding(horizontal = Theme.Space.XSmall, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                Modifier.size(5.dp)
                    .clip(shape)
                    .background(Theme.Colors.Accent),
            )
            AppText(badge, style = Theme.Type.Micro, color = Theme.Colors.MediaSecondary, maxLines = 1)
        }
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
) {
    val statusText = when (record?.status) {
        null -> if (available) (if (downloadMode) "点此缓存" else null) else "无地址"
        OfflineStatus.QUEUED -> "排队中"
        OfflineStatus.WAITING -> "等 Wi-Fi"
        OfflineStatus.DOWNLOADING -> record.downloadPercent?.let { "$it%" } ?: "下载中"
        OfflineStatus.PAUSED -> "已暂停"
        OfflineStatus.COMPLETED -> "已缓存"
        OfflineStatus.FAILED -> "重试"
    }
    val onMedia = LocalVideoBackdrop.current != null
    val primaryText = if (onMedia) VideoOverlayTokens.TextPrimary else Theme.Colors.Text
    val secondaryText = if (onMedia) VideoOverlayTokens.TextSecondary else Theme.Colors.Secondary
    val mutedText = if (onMedia) VideoOverlayTokens.TextSecondary.copy(alpha = 0.72f) else Theme.Colors.Muted
    val statusColor = when {
        record?.status == OfflineStatus.COMPLETED || record?.status == OfflineStatus.DOWNLOADING -> Theme.Colors.Accent
        record?.status == OfflineStatus.FAILED -> if (onMedia) VideoOverlayTokens.Danger else Theme.Colors.Danger
        else -> mutedText
    }
    val shape = RoundedCornerShape(16.dp)
    val tileBackground = when {
        downloadMode && record?.status == OfflineStatus.COMPLETED -> Theme.Colors.AccentSurface.copy(alpha = if (onMedia) 0.42f else .72f)
        selected && !downloadMode -> if (onMedia) Theme.Colors.Accent.copy(alpha = 0.24f) else Theme.Colors.AccentSurface.copy(alpha = .82f)
        onMedia -> VideoOverlayTokens.CardSurface
        else -> Theme.Colors.Surface.copy(alpha = if (Theme.isDark) .24f else .38f)
    }
    val tileBorder = when {
        selected && !downloadMode -> Theme.Colors.Accent.copy(alpha = .72f)
        downloadMode && record != null -> Theme.Colors.Accent.copy(alpha = .50f)
        onMedia -> VideoOverlayTokens.FieldBorder
        else -> Theme.Glass.RimLight
    }
    val tileAction = if (downloadMode) onDownloadAction else onPlay
    val badgeIcon = when {
        record?.status == OfflineStatus.COMPLETED -> Theme.IconPaths.Check
        record?.status == OfflineStatus.DOWNLOADING || record?.status == OfflineStatus.QUEUED || record?.status == OfflineStatus.WAITING -> Theme.IconPaths.Pause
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
            .padding(horizontal = Theme.Space.Small, vertical = Theme.Space.XSmall),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
            if (selected && !downloadMode) {
                Box(
                    Modifier.size(6.dp)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(Theme.Colors.Accent),
                )
            }
            AppText(
                label,
                style = Theme.Type.NumericCaption,
                color = if (selected && !downloadMode) Theme.Colors.Accent else if (available) primaryText else mutedText,
                maxLines = Playback.FirstEpisode,
                modifier = Modifier.weight(Theme.Size.Weight),
            )
            if (badgeIcon != null) {
                AppIcon(
                    badgeIcon,
                    Modifier.size(13.dp),
                    tint = if (record?.status == OfflineStatus.COMPLETED || record?.status == OfflineStatus.DOWNLOADING) Theme.Colors.Accent else secondaryText,
                )
            }
        }
        if (!downloadMode && available && progress != null && progress.fraction > 0f) {
            AppText(if (progress.watched) "已看完" else formatTime(progress.position),
                style = Theme.Type.Micro, color = secondaryText, maxLines = 1,
                modifier = Modifier.fillMaxWidth())
            Box(Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(1.dp))
                .background(Theme.Colors.Accent.copy(alpha = .16f))) {
                Box(Modifier.fillMaxWidth(if (progress.watched) 1f else progress.fraction)
                    .fillMaxHeight().background(Theme.Colors.Accent))
            }
        } else statusText?.let {
            AppText(it, style = Theme.Type.Micro, color = statusColor, maxLines = Playback.FirstEpisode, modifier = Modifier.fillMaxWidth())
        }
    }
}
