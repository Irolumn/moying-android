package com.moying.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 屏幕右下角浮层互斥优先级槽位：报错 > 自动连播卡 > 倍速条 > 跳过片头 > 空。 */
internal enum class BottomRightOverlaySlot {
    NONE,
    ERROR,
    AUTO_NEXT,
    SPEED_PICKER,
    INTRO_SKIP,
}

internal fun resolveBottomRightOverlay(
    hasError: Boolean,
    showAutoNext: Boolean,
    showSpeed: Boolean,
    showIntroSkip: Boolean,
): BottomRightOverlaySlot = when {
    hasError -> BottomRightOverlaySlot.ERROR
    showAutoNext -> BottomRightOverlaySlot.AUTO_NEXT
    showSpeed -> BottomRightOverlaySlot.SPEED_PICKER
    showIntroSkip -> BottomRightOverlaySlot.INTRO_SKIP
    else -> BottomRightOverlaySlot.NONE
}

/** 视频舞台中央状态浮层：解析中、缓冲速度液态玻璃胶囊及播放报错的重试/换源/切内核急救三件套。 */
@Composable
internal fun BoxScope.PlayerCenterStatusOverlay(
    heroOpeningActive: Boolean,
    active: Boolean,
    resolving: Boolean,
    error: String?,
    resolutionError: String?,
    currentUrl: String,
    isBuffering: Boolean,
    bufferingBytesPerSecond: Long,
    waitingForConnection: Boolean,
    reconnectAttempt: Int,
    currentEngine: PlaybackEngine,
    reducedMotion: Boolean,
    autoSwitching: Boolean = false,
    onCancelAutoSwitch: (() -> Unit)? = null,
    onRetry: () -> Unit,
    onSwitchSource: (() -> Unit)?,
    onSwitchFallbackEngine: (PlaybackEngine) -> Unit,
) {
    if (heroOpeningActive) return
    Column(
        Modifier.align(Alignment.Center),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        val message = when {
            autoSwitching -> "线路异常，正在自动切换可用片源…"
            resolving -> "正在解析播放地址…"
            waitingForConnection && resolutionError == null -> "网络已断开，联网后继续播放"
            error != null -> error
            isBuffering && reconnectAttempt > 0 -> "正在重连 · 第 ${reconnectAttempt} 次"
            currentUrl.isBlank() -> "暂无可播放地址"
            isBuffering -> if (bufferingBytesPerSecond > 0L) {
                "正在缓冲… ${formatSpeed(bufferingBytesPerSecond)}"
            } else "正在缓冲…"
            else -> null
        }
        if (message != null) {
            val isLoadingMessage = autoSwitching || resolving || (error == null && currentUrl.isNotBlank() && isBuffering)
            val pillShape = RoundedCornerShape(Theme.Radius.Pill)
            GlassSurface(
                shape = pillShape,
                tint = Theme.Glass.VideoGlassTint,
                lightResponse = false,
                style = CatalogGlassStyle.OSHIN_CONTROL,
            ) {
                Row(
                    Modifier.padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                ) {
                    if (isLoadingMessage) {
                        BufferingGlassSpinner(reducedMotion = reducedMotion)
                    }
                    AppText(
                        message,
                        style = Theme.Type.Caption,
                        color = Theme.Colors.OnMedia,
                    )
                }
            }
        }
        if (active && autoSwitching && onCancelAutoSwitch != null) {
            ActionButton("取消自动换源", onCancelAutoSwitch, primary = false)
        }
        if (active && (error != null || (currentUrl.isBlank() && !resolving)) && !autoSwitching) {
            Row(horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                if (onSwitchSource != null) ActionButton("智能换源", onSwitchSource)
                ActionButton(if (onSwitchSource == null) "重新播放" else "重试线路", onRetry, primary = onSwitchSource == null)
            }
            if ((error != null && resolutionError == null && currentUrl.isNotBlank()) || (currentUrl.isBlank() && !resolving)) {
                val fallbackEngine = if (currentEngine == PlaybackEngine.MEDIA3) {
                    PlaybackEngine.SYSTEM
                } else PlaybackEngine.MEDIA3
                val fallbackLabel = if (fallbackEngine == PlaybackEngine.SYSTEM) {
                    "切到系统内核并续播"
                } else "切到 Media3 并续播"
                ActionButton(
                    fallbackLabel,
                    { onSwitchFallbackEngine(fallbackEngine) },
                    primary = false,
                )
            }
        }
    }
}

/** 视频舞台顶部微胶囊：竖屏左上返回键、右上角内核状态徽标与左上角 DLNA 投屏状态胶囊。 */
@Composable
internal fun BoxScope.PlayerTopStageBadges(
    fullscreen: Boolean,
    active: Boolean,
    pipMode: Boolean,
    playbackControlsVisible: Boolean,
    heroOpeningActive: Boolean,
    engineStatusLabel: String,
    castDevice: DlnaDevice?,
    reducedMotion: Boolean,
    onOpenCastPanel: () -> Unit,
    onBack: (() -> Unit)? = null,
    onOpenMoreSettings: (() -> Unit)? = null,
    videoPlaying: Boolean = true,
) {
    // 竖屏画面左上角液态玻璃返回圆钮：点击画面、缓冲加载、暂停或出错时清晰显现；顺畅播片收起控件后自动隐去，不挡画面。
    val showPortraitBack = !fullscreen && active && !pipMode && !heroOpeningActive && onBack != null &&
        (playbackControlsVisible || !videoPlaying)
    AnimatedVisibility(
        visible = showPortraitBack,
        modifier = Modifier.align(Alignment.TopStart).padding(Theme.Space.Medium),
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)),
    ) {
        GlassSurface(
            Modifier.size(38.dp),
            shape = RoundedCornerShape(Theme.Radius.Pill),
            tint = Theme.Glass.VideoGlassTint,
            lightResponse = false,
            style = CatalogGlassStyle.OSHIN_CONTROL,
            pressDeformation = true,
        ) {
            Box(
                Modifier.fillMaxSize()
                    .hapticClickable { onBack?.invoke() }
                    .semantics { contentDescription = "返回上一页" },
                contentAlignment = Alignment.Center,
            ) {
                AppIcon(Theme.IconPaths.Back, Modifier.size(18.dp), tint = Theme.Colors.OnMedia)
            }
        }
    }
    // 竖屏画面右上角微胶囊：随播放控件淡入淡出，展示当前生效的播放内核并可轻点直达更多设置。
    AnimatedVisibility(
        visible = !fullscreen && active && playbackControlsVisible && !heroOpeningActive,
        modifier = Modifier.align(Alignment.TopEnd).padding(Theme.Space.Medium),
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)),
    ) {
        Box(
            Modifier.then(
                if (onOpenMoreSettings != null) Modifier.hapticClickable(onClick = onOpenMoreSettings)
                else Modifier,
            ),
        ) {
            EngineStatusCapsule(engineStatusLabel)
        }
    }
    // 已连接电视投屏时在画面左上角显示常驻轻巧玻璃状态胶囊，点按可随时打开遥控面板；竖屏返回键显出时自动右让不重叠。
    val castBadgeInset = if (fullscreen) {
        Modifier.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Top + WindowInsetsSides.Start))
    } else Modifier
    AnimatedVisibility(
        visible = active && !pipMode && !heroOpeningActive && castDevice != null && (!fullscreen || !playbackControlsVisible),
        modifier = Modifier.align(Alignment.TopStart)
            .then(castBadgeInset)
            .padding(
                start = if (showPortraitBack) Theme.Space.Medium + 46.dp else Theme.Space.Medium,
                top = Theme.Space.Medium,
                end = Theme.Space.Medium,
                bottom = Theme.Space.Medium,
            ),
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)),
    ) {
        castDevice?.let { activeTv ->
            GlassSurface(
                shape = RoundedCornerShape(Theme.Radius.Pill),
                tint = lerp(Theme.Glass.VideoGlassTint, Theme.Colors.Accent, 0.22f),
                lightResponse = false,
                style = CatalogGlassStyle.OSHIN_CONTROL,
                pressDeformation = true,
            ) {
                Box(
                    Modifier.hapticClickable(onClick = onOpenCastPanel)
                        .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.XSmall),
                ) {
                    AppText(
                        "投屏中 · ${activeTv.name}",
                        style = Theme.Type.Micro,
                        color = Theme.Colors.OnMedia,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

/** 显式暂停时在画面中央显示的克制液态玻璃播放按钮。 */
@Composable
internal fun BoxScope.PlayerCenterPausePlayButton(
    visible: Boolean,
    lift: Dp,
    reducedMotion: Boolean,
    onClick: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(Alignment.Center).offset(y = -lift),
        enter = fadeIn(AppleMotion.floatSnappy(reducedMotion)) + scaleIn(initialScale = 0.80f, animationSpec = AppleMotion.floatBouncy(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) + scaleOut(targetScale = 0.86f, animationSpec = AppleMotion.floatSnappy(reducedMotion)),
    ) {
        GlassSurface(
            Modifier.size(Theme.Size.CenterPlayButton),
            surfaceOverlay = { outline -> drawOutline(outline, Color.Black.copy(alpha = .34f)) },
            shape = RoundedCornerShape(Theme.Radius.Pill),
            tint = Theme.Glass.VideoGlassTint,
            style = CatalogGlassStyle.SCROLL,
            pressDeformation = true,
        ) {
            Box(
                Modifier.fillMaxSize().hapticClickable(onClick = onClick)
                    .semantics { contentDescription = "继续播放" },
                contentAlignment = Alignment.Center,
            ) {
                AppIcon(
                    Theme.IconPaths.Play,
                    Modifier.offset(x = 1.5.dp).size(Theme.Size.CenterPlayIcon),
                    tint = Theme.Colors.OnMedia,
                    filled = true,
                )
            }
        }
    }
}

/** 全屏防误触锁屏/解锁液态玻璃浮钮：解锁态贴左侧，锁定态跟随用户最近点击的一侧边缘弹出，方便左右手单手解锁。 */
@Composable
internal fun BoxScope.PlayerScreenLockButton(
    visible: Boolean,
    locked: Boolean,
    reducedMotion: Boolean,
    onToggleLock: () -> Unit,
    alignEnd: Boolean = false,
) {
    val direction = LocalLayoutDirection.current
    val cutoutPadding = WindowInsets.displayCutout.asPaddingValues()
    val startInset = maxOf(Theme.Space.Large, cutoutPadding.calculateStartPadding(direction))
    val endInset = maxOf(Theme.Space.Large, cutoutPadding.calculateEndPadding(direction))
    val onRight = locked && alignEnd
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(if (onRight) Alignment.CenterEnd else Alignment.CenterStart)
            .padding(
                start = if (onRight) Theme.Space.None else startInset,
                end = if (onRight) endInset else Theme.Space.None,
            ),
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
            slideInHorizontally(AppleMotion.offsetSmooth(reducedMotion)) { if (onRight) it / 3 else -it / 3 } +
            scaleIn(initialScale = 0.92f, animationSpec = AppleMotion.floatSmooth(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSmooth(reducedMotion)) +
            slideOutHorizontally(AppleMotion.offsetSmooth(reducedMotion)) { if (onRight) it / 3 else -it / 3 },
    ) {
        GlassSurface(
            Modifier.then(if (locked) Modifier.height(50.dp) else Modifier.size(50.dp)),
            shape = RoundedCornerShape(Theme.Radius.Pill),
            tint = if (locked) lerp(Theme.Glass.VideoGlassTint, Theme.Colors.Accent, .30f) else Theme.Glass.VideoGlassTint,
            style = CatalogGlassStyle.SCROLL,
            pressDeformation = true,
        ) {
            Row(
                Modifier.then(if (locked) Modifier.fillMaxHeight().padding(horizontal = Theme.Space.Medium) else Modifier.fillMaxSize())
                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                    .hapticClickable(onClick = onToggleLock)
                    .semantics { contentDescription = if (locked) "解锁屏幕" else "锁定屏幕" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            ) {
                AnimatedSymbolIcon(
                    pathData = if (locked) Theme.IconPaths.Lock else Theme.IconPaths.Unlock,
                    tint = if (locked) Theme.Colors.Accent else Theme.Colors.OnMedia,
                )
                if (locked) {
                    AppText("解锁", style = Theme.Type.Caption, color = Theme.Colors.OnMedia, maxLines = 1)
                }
            }
        }
    }
}

/** 全屏右侧对称一键抓拍精彩书签液态玻璃浮钮（与左侧锁屏键对称，自动避让右侧异形挖孔）。 */
@Composable
internal fun BoxScope.PlayerQuickCaptureButton(
    visible: Boolean,
    capturing: Boolean,
    reducedMotion: Boolean,
    onCapture: () -> Unit,
) {
    val rightCutoutInset = WindowInsets.displayCutout.asPaddingValues().calculateEndPadding(LocalLayoutDirection.current)
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(Alignment.CenterEnd).padding(end = maxOf(Theme.Space.Large, rightCutoutInset)),
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
            slideInHorizontally(AppleMotion.offsetSmooth(reducedMotion)) { it / 3 } +
            scaleIn(initialScale = 0.92f, animationSpec = AppleMotion.floatSmooth(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSmooth(reducedMotion)) +
            slideOutHorizontally(AppleMotion.offsetSmooth(reducedMotion)) { it / 3 },
    ) {
        GlassSurface(
            Modifier.size(50.dp),
            shape = RoundedCornerShape(Theme.Radius.Pill),
            tint = if (capturing) lerp(Theme.Glass.VideoGlassTint, Theme.Colors.Accent, .30f) else Theme.Glass.VideoGlassTint,
            style = CatalogGlassStyle.SCROLL,
            pressDeformation = true,
        ) {
            Box(
                Modifier.fillMaxSize()
                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                    .hapticClickable(enabled = !capturing, onClick = onCapture)
                    .semantics { contentDescription = "抓拍精彩书签" },
                contentAlignment = Alignment.Center,
            ) {
                if (capturing) {
                    BufferingGlassSpinner(reducedMotion = reducedMotion)
                } else {
                    AppIcon(Theme.IconPaths.Camera, tint = Theme.Colors.OnMedia)
                }
            }
        }
    }
}

/** 全屏顶部三区精简顶栏：左区返回+标题+内核，右区自隐时钟电量+收藏+投屏+更多设置，彻底消除拥挤遮挡。 */
@Composable
internal fun BoxScope.PlayerFullscreenTopBar(
    visible: Boolean,
    landscape: Boolean,
    cutoutTop: Dp,
    movieTitle: String,
    episodeName: String,
    engineStatusLabel: String,
    isFavorite: Boolean,
    onToggleFavorite: (() -> Unit)?,
    castActive: Boolean,
    onOpenCast: (() -> Unit)?,
    onOpenMoreSettings: () -> Unit,
    onExitFullscreen: () -> Unit,
    reducedMotion: Boolean,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth(),
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
            slideInVertically(AppleMotion.offsetSmooth(reducedMotion)) { -it / 2 },
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) +
            slideOutVertically(AppleMotion.offsetSnappy(reducedMotion)) { -it / 2 },
    ) {
        val titleStart = if (landscape) fullscreenBackStartPadding(cutoutTop) else Theme.Space.XSmall
        val topBarBlocker = remember { MutableInteractionSource() }
        val safeInsets = if (landscape) WindowInsets.displayCutout.only(WindowInsetsSides.Top + WindowInsetsSides.End)
            else WindowInsets.displayCutout
        Row(
            Modifier.fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.72f),
                        0.68f to Color.Black.copy(alpha = 0.54f),
                        1f to Color.Transparent,
                    ),
                )
                .clickable(interactionSource = topBarBlocker, indication = null, onClick = {})
                .windowInsetsPadding(safeInsets)
                .padding(start = titleStart, end = Theme.Space.Medium, top = Theme.Space.XSmall, bottom = Theme.Space.Small)
                .height(Theme.Size.Touch),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
        ) {
            // 左区：返回 + 跑马灯标题 + 内核徽标（自适应占据充裕剩余宽度）。
            Row(
                Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconAction(
                    "退出全屏",
                    Theme.IconPaths.Back,
                    onExitFullscreen,
                    iconOffsetX = if (landscape) PlaybackToggleIconOffset else Theme.Space.None,
                    cancelOnDrag = false,
                )
                val titleMarquee = if (reducedMotion) Modifier else Modifier.basicMarquee(initialDelayMillis = 1_500)
                val displayTitle = listOf(movieTitle, episodeName).filter { it.isNotBlank() }.joinToString(" · ")
                AppText(
                    displayTitle,
                    style = Theme.Type.Label,
                    maxLines = Playback.FirstEpisode,
                    modifier = Modifier.weight(Theme.Size.Weight, fill = false).then(titleMarquee),
                )
                Spacer(Modifier.width(Theme.Space.XSmall))
                EngineStatusCapsule(engineStatusLabel, glass = false)
            }
            // 右区：紧凑时钟电量（系统状态栏下拉时自动淡隐）+ 收藏 + 投屏（横屏）+ 更多设置（收纳画面比例/定时/片头/内核）。
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                PlayerStatusCompactCluster()
                if (onToggleFavorite != null) {
                    FavoriteButton(isFavorite, onToggleFavorite, title = movieTitle)
                }
                if (landscape && onOpenCast != null) {
                    IconAction(
                        label = if (castActive) "投屏控制" else "电视投屏",
                        path = Theme.IconPaths.Cast,
                        onClick = onOpenCast,
                        tint = if (castActive) Theme.Colors.Accent else Theme.Colors.OnMedia,
                        cancelOnDrag = false,
                    )
                }
                IconAction(
                    label = "更多播放设置",
                    path = Theme.IconPaths.More,
                    onClick = onOpenMoreSettings,
                    tint = Theme.Colors.OnMedia,
                    cancelOnDrag = false,
                )
            }
        }
    }
}

/** 全屏底部液态玻璃控制坞（自动避让横屏左右异形屏挖孔与底部手势条，竖屏全屏优雅切换双排不挤压时间码）。 */
@Composable
internal fun BoxScope.PlayerFullscreenBottomDock(
    visible: Boolean,
    onDockMeasured: (Int) -> Unit,
    moveExtrasToTop: Boolean,
    showSeriesActions: Boolean,
    playbackKey: String,
    position: Long,
    knownDuration: Long,
    bufferedPosition: Long,
    playing: Boolean,
    animateFlow: Boolean,
    canNext: Boolean,
    speed: Float,
    muted: Boolean,
    seekDetents: List<Float>,
    seekMarkers: List<Float>,
    trackMarkers: SeekTrackMarkers,
    onSeekPreview: (Long?) -> Unit,
    onScrubPrecisionChange: (ScrubPrecision) -> Unit,
    hasActiveSubtitle: Boolean,
    danmakuActive: Boolean = false,
    bookmarkCount: Int = 0,
    castActive: Boolean,
    reducedMotion: Boolean,
    onSeek: (Long) -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onSpeed: () -> Unit,
    onToggleMute: () -> Unit,
    onEnterPip: (() -> Unit)?,
    onOpenPanel: (String) -> Unit,
    onToggleFullscreen: () -> Unit,
    onOpenSubtitle: () -> Unit,
    onOpenDanmaku: (() -> Unit)? = null,
    onOpenBookmarks: (() -> Unit)? = null,
    onOpenCast: (() -> Unit)?,
    onOpenMoreSettings: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .onSizeChanged { onDockMeasured(it.height) }
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
            .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
            slideInVertically(AppleMotion.offsetSmooth(reducedMotion)) { it / 2 },
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) +
            slideOutVertically(AppleMotion.offsetSnappy(reducedMotion)) { it / 2 },
    ) {
        val dockShape = RoundedCornerShape(26.dp)
        val dockBlocker = remember { MutableInteractionSource() }
        GlassSurface(
            Modifier.fillMaxWidth()
                .clickable(interactionSource = dockBlocker, indication = null, onClick = {}),
            shape = dockShape,
            tint = Theme.Glass.VideoGlassTint,
            lightResponse = false,
            style = CatalogGlassStyle.SCROLL,
        ) {
            PlaybackControls(
                // 在玻璃采样层之上加衬底，避免明亮帧被再次采样后淹没白色按钮。
                modifier = Modifier.graphicsLayer().background(Color.Black.copy(alpha = 0.60f), dockShape),
                fullscreen = true,
                playbackKey = playbackKey,
                position = position,
                knownDuration = knownDuration,
                bufferedPosition = bufferedPosition,
                playing = playing,
                animateFlow = animateFlow,
                canNext = canNext,
                speed = speed,
                scaleModeLabel = null,
                sleepTimerLabel = null,
                detentFractions = seekDetents,
                markerFractions = seekMarkers,
                trackMarkers = trackMarkers,
                onSeekPreview = onSeekPreview,
                onScrubPrecisionChange = onScrubPrecisionChange,
                onSeek = onSeek,
                onPlayPause = onPlayPause,
                onNext = onNext,
                onSpeed = onSpeed,
                onCycleScale = null,
                onSleepTimer = null,
                onEnterPip = onEnterPip,
                onPanel = onOpenPanel,
                onToggleFullscreen = onToggleFullscreen,
                onSubtitle = onOpenSubtitle,
                subtitleActive = hasActiveSubtitle,
                onDanmaku = onOpenDanmaku,
                danmakuActive = danmakuActive,
                onBookmarks = if (moveExtrasToTop) null else onOpenBookmarks,
                bookmarkCount = bookmarkCount,
                showSeriesActions = showSeriesActions,
                onCast = if (moveExtrasToTop) null else onOpenCast,
                castActive = castActive,
                muted = muted,
                onToggleMute = onToggleMute,
                onMoreSettings = onOpenMoreSettings,
            )
        }
    }
}

/** 自动连播下一集 / 片尾跳过倒计时胶囊。 */
@Composable
internal fun BoxScope.PlayerAutoNextCard(
    visible: Boolean,
    fullscreen: Boolean,
    playbackControlsVisible: Boolean,
    upcomingEpisode: Episode?,
    displayedCountdown: Int,
    autoNextFromOutro: Boolean,
    reducedMotion: Boolean,
    onCancel: () -> Unit,
    onPlayNow: (Int) -> Unit,
    compactFullscreenDock: Boolean = false,
) {
    val dockExtra = if (compactFullscreenDock) 40.dp else Theme.Space.None
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(Alignment.BottomEnd).padding(
            end = Theme.Space.Medium,
            bottom = if (fullscreen && playbackControlsVisible) Theme.Size.PlayerControlsHeight + Theme.Space.Large + dockExtra else Theme.Space.Medium,
        ),
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
            slideInVertically(AppleMotion.offsetSmooth(reducedMotion)) { it / 2 } +
            scaleIn(initialScale = 0.94f, animationSpec = AppleMotion.floatSmooth(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSmooth(reducedMotion)) +
            slideOutVertically(AppleMotion.offsetSmooth(reducedMotion)) { it / 2 },
    ) {
        upcomingEpisode?.let { upcoming ->
            GlassSurface(
                shape = RoundedCornerShape(Theme.Radius.Card),
                tint = Theme.Glass.VideoGlassTint,
                style = CatalogGlassStyle.SCROLL,
            ) {
                Row(
                    Modifier.padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                ) {
                    Column {
                        RollingNumericText(
                            value = displayedCountdown,
                            prefix = if (autoNextFromOutro) "跳过片尾 · " else "",
                            suffix = if (autoNextFromOutro) "s 后连播" else "s 后自动播放下一集",
                            style = Theme.Type.NumericMicro,
                            color = Theme.Colors.MediaSecondary,
                        )
                        AppText(upcoming.name, style = Theme.Type.Label, color = Theme.Colors.OnMedia, maxLines = 1)
                    }
                    PlayerChip("取消", onCancel)
                    PlayerChip("立即播", { onPlayNow(upcoming.number) }, selected = true)
                }
            }
        }
    }
}

/** 跳过片头浮钮与全屏片头设置入口、以及左下角下一集预缓冲指示胶囊。 */
@Composable
internal fun BoxScope.PlayerIntroSkipAndNextBufferOverlays(
    showSkipRow: Boolean,
    showIntroSkip: Boolean,
    fullscreen: Boolean,
    playbackControlsVisible: Boolean,
    showNextBufferPill: Boolean,
    nextBufferLabel: String?,
    reducedMotion: Boolean,
    onSkipIntro: () -> Unit,
    onOpenIntroSettings: () -> Unit,
    compactFullscreenDock: Boolean = false,
) {
    val dockExtra = if (compactFullscreenDock) 40.dp else Theme.Space.None
    AnimatedVisibility(
        visible = showSkipRow,
        modifier = Modifier.align(Alignment.BottomEnd).padding(
            end = Theme.Space.Small,
            bottom = if (fullscreen && playbackControlsVisible)
                Theme.Size.PlayerControlsHeight + Theme.Space.Large + dockExtra else Theme.Space.Small,
        ),
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
            slideInHorizontally(AppleMotion.offsetSmooth(reducedMotion)) { it / 3 },
        exit = fadeOut(AppleMotion.floatSmooth(reducedMotion)) +
            slideOutHorizontally(AppleMotion.offsetSmooth(reducedMotion)) { it / 3 },
    ) {
        if (showIntroSkip) {
            IntroSkipButton(onClick = onSkipIntro)
        }
    }
    AnimatedVisibility(
        visible = showNextBufferPill,
        modifier = Modifier.align(Alignment.BottomStart)
            .padding(start = Theme.Space.Page, bottom = Theme.Size.PlayerControlsHeight + Theme.Space.Large + dockExtra),
        enter = fadeIn(AppleMotion.floatSnappy(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)),
    ) {
        GlassSurface(
            shape = RoundedCornerShape(Theme.Radius.Pill),
            tint = Theme.Glass.VideoGlassTint,
            lightResponse = false,
            style = CatalogGlassStyle.OSHIN_CONTROL,
        ) {
            AppText(
                nextBufferLabel.orEmpty(),
                style = Theme.Type.NumericMicro,
                color = Theme.Colors.OnMedia,
                modifier = Modifier.padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.XSmall),
            )
        }
    }
}

/** 浮动倍速选择液态玻璃条。 */
@Composable
internal fun BoxScope.PlayerSpeedPickerOverlay(
    visible: Boolean,
    fullscreen: Boolean,
    currentSpeed: Float,
    reducedMotion: Boolean,
    onSelectSpeed: (Float) -> Unit,
    compactFullscreenDock: Boolean = false,
) {
    val dockExtra = if (compactFullscreenDock) 40.dp else Theme.Space.None
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(Alignment.BottomEnd).padding(
            end = Theme.Space.Small,
            bottom = if (fullscreen) Theme.Size.PlayerControlsHeight + Theme.Space.Large + dockExtra else Theme.Space.Small,
        ),
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
            scaleIn(initialScale = 0.92f, transformOrigin = TransformOrigin(1f, 1f), animationSpec = AppleMotion.floatSmooth(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSmooth(reducedMotion)) +
            scaleOut(targetScale = 0.94f, transformOrigin = TransformOrigin(1f, 1f), animationSpec = AppleMotion.floatSmooth(reducedMotion)),
    ) {
        val pickerBlocker = remember { MutableInteractionSource() }
        GlassSurface(
            Modifier.padding(start = Theme.Space.Small)
                .widthIn(max = 360.dp)
                .clickable(interactionSource = pickerBlocker, indication = null, onClick = {}),
            shape = RoundedCornerShape(Theme.Radius.Pill),
            tint = Theme.Glass.VideoGlassTint,
            style = CatalogGlassStyle.OSHIN_CONTROL,
        ) {
            Row(
                Modifier.height(Theme.Size.PlayerControlsRow)
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = Theme.Space.Small),
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Playback.Speeds.forEach { speed ->
                    val label = if (speed % 1f == 0f) "${speed.toInt()}×" else "${speed}×"
                    PlayerChip(label, { onSelectSpeed(speed) }, kotlin.math.abs(currentSpeed - speed) < 0.01f)
                }
            }
        }
    }
}

/** 手势与状态提示 HUD：亮度/音量/长按倍速采用不挡人脸的顶部灵动岛胶囊，横滑定位保持居中进度反馈卡。 */
@Composable
internal fun BoxScope.PlayerGestureFeedbackOverlay(
    visible: Boolean,
    hud: GestureFeedback?,
    gestureActive: Boolean,
    holdSpeedActive: Boolean,
    fullscreen: Boolean,
    cutoutTop: Dp,
    reducedMotion: Boolean,
) {
    val isTopIsland = hud != null && (
        holdSpeedActive ||
            hud.kind == GestureFeedbackKind.HOLD_SPEED ||
            hud.kind == GestureFeedbackKind.BRIGHTNESS ||
            hud.kind == GestureFeedbackKind.VOLUME
        )
    val feedbackPlacement = if (isTopIsland) Modifier
        .padding(top = if (fullscreen) cutoutTop + Theme.Size.PlayerStatusHeight + Theme.Space.Small else Theme.Space.Medium)
        else Modifier.padding(Theme.Space.Page)
    AnimatedVisibility(
        visible = visible && hud != null,
        modifier = Modifier.align(if (isTopIsland) Alignment.TopCenter else Alignment.Center).then(feedbackPlacement),
        enter = fadeIn(AppleMotion.floatSnappy(reducedMotion)) +
            scaleIn(initialScale = 0.92f, animationSpec = AppleMotion.floatSnappy(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) +
            scaleOut(targetScale = 0.95f, animationSpec = AppleMotion.floatSnappy(reducedMotion)),
    ) {
        hud?.let { activeHud ->
            GlassSurface(
                shape = RoundedCornerShape(if (isTopIsland) Theme.Radius.Pill else Theme.Radius.Card),
                tint = Theme.Glass.VideoGlassTint,
                lightResponse = false,
                style = CatalogGlassStyle.OSHIN_CONTROL,
                surfaceOverlay = { outline -> drawOutline(outline, VideoOverlayTokens.DrawerScrim) },
            ) {
                if (isTopIsland) {
                    // 顶部灵动岛紧凑横向条：图标 + 丝滑细进度条 + 等宽数值，不遮挡中央画面。
                    Row(
                        Modifier.padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        when (activeHud.kind) {
                            GestureFeedbackKind.BRIGHTNESS -> AppIcon(Theme.IconPaths.Brightness, Modifier.size(Theme.Size.SmallIcon), tint = Theme.Colors.Accent)
                            GestureFeedbackKind.VOLUME -> AppIcon(
                                if ((activeHud.progress ?: 1f) <= 0.001f) Theme.IconPaths.VolumeMute else Theme.IconPaths.Volume,
                                Modifier.size(Theme.Size.SmallIcon),
                                tint = Theme.Colors.Accent,
                            )
                            GestureFeedbackKind.HOLD_SPEED -> AppIcon(Theme.IconPaths.Speed, Modifier.size(Theme.Size.SmallIcon), tint = Theme.Colors.Accent)
                            else -> Unit
                        }
                        activeHud.progress?.let { fraction ->
                            Box(
                                Modifier.width(88.dp).height(4.dp)
                                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                                    .background(Theme.Colors.OnMedia.copy(alpha = .24f)),
                            ) {
                                Box(
                                    Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight()
                                        .background(Theme.Colors.Accent),
                                )
                            }
                        }
                        AppText(
                            activeHud.text,
                            style = Theme.Type.NumericLabel,
                            color = Theme.Colors.OnMedia,
                            maxLines = 1,
                        )
                    }
                } else {
                    Column(
                        Modifier.padding(
                            horizontal = Theme.Space.Large,
                            vertical = Theme.Space.Medium,
                        ),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        AppText(
                            activeHud.text,
                            style = Theme.Type.NumericLabel,
                            color = if (activeHud.cancelled) Theme.Colors.BatteryLow else Theme.Colors.OnMedia,
                        )
                        activeHud.progress?.let { fraction ->
                            val barColor = if (activeHud.cancelled) Theme.Colors.BatteryLow else Theme.Colors.Accent
                            Box(
                                Modifier.width(148.dp).height(4.dp)
                                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                                    .background(Theme.Colors.OnMedia.copy(alpha = .24f)),
                            ) {
                                Box(
                                    Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight()
                                        .background(barColor),
                                )
                            }
                            if (gestureActive && activeHud.kind == GestureFeedbackKind.SEEK && !activeHud.cancelled) {
                                AppText("上滑可取消定位", style = Theme.Type.Micro, color = Theme.Colors.MediaSecondary)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** 左右双击快退/快进侧边叠加涟漪（显示实际累计时长和落点）。 */
@Composable
internal fun BoxScope.DoubleTapSeekRippleOverlay(
    visible: Boolean,
    isForward: Boolean,
    accumulatedMillis: Long,
    targetMillis: Long,
    reducedMotion: Boolean,
) {
    AnimatedVisibility(
        visible = visible && accumulatedMillis > 0,
        modifier = Modifier.align(if (isForward) Alignment.CenterEnd else Alignment.CenterStart)
            .fillMaxHeight()
            .fillMaxWidth(0.36f),
        enter = fadeIn(AppleMotion.floatSnappy(reducedMotion)) +
            scaleIn(initialScale = 0.86f, animationSpec = AppleMotion.floatSnappy(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)),
    ) {
        val curveShape = if (isForward) {
            RoundedCornerShape(topStart = 120.dp, bottomStart = 120.dp)
        } else {
            RoundedCornerShape(topEnd = 120.dp, bottomEnd = 120.dp)
        }
        Box(
            Modifier.fillMaxSize()
                .clip(curveShape)
                .background(
                    Brush.horizontalGradient(
                        if (isForward) listOf(Color.Transparent, Color.White.copy(alpha = 0.16f))
                        else listOf(Color.White.copy(alpha = 0.16f), Color.Transparent),
                    ),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.background(VideoOverlayTokens.DrawerScrim, RoundedCornerShape(20.dp))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val label = PlayerSeekPolicy.durationLabel(accumulatedMillis)
                AppText(
                    if (isForward) "+$label" else "−$label",
                    style = Theme.Type.Title,
                    color = Theme.Colors.OnMedia,
                    maxLines = 1,
                )
                AppText(
                    formatTime(targetMillis),
                    style = Theme.Type.Micro,
                    color = Theme.Colors.MediaSecondary,
                    maxLines = 1,
                )
            }
        }
    }
}

/** DLNA 投屏专属影院遥控舞台：投屏生效时优雅接管视频画布，提供电视播放/暂停、±15s、遥控面板与退出投屏。 */
@Composable
internal fun BoxScope.PlayerCastRemoteStage(
    device: DlnaDevice?,
    playbackInfo: DlnaPlaybackInfo?,
    statusMessage: String?,
    episodeName: String,
    onPlay: () -> Unit,
    onPause: () -> Unit,
    onSeekDelta: (Long) -> Unit,
    onOpenPanel: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val activeTv = device ?: return
    val isPlayingTv = playbackInfo?.transportState?.equals("PLAYING", ignoreCase = true) == true
    val tvPos = playbackInfo?.positionMillis ?: 0L
    val tvDur = playbackInfo?.durationMillis ?: 0L
    Box(
        Modifier.matchParentSize()
            .background(Color(0xD80A0E17))
            .padding(Theme.Space.Large),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                AppIcon(Theme.IconPaths.Cast, Modifier.size(18.dp), tint = Theme.Colors.Accent)
                AppText(
                    "正在「${activeTv.name}」投屏播放",
                    style = Theme.Type.Label,
                    color = Theme.Colors.OnMedia,
                    maxLines = 1,
                )
            }
            val subText = listOfNotNull(
                episodeName.takeIf { it.isNotBlank() },
                if (tvDur > 0L) "${formatTime(tvPos)} / ${formatTime(tvDur)}" else statusMessage?.takeIf { it.isNotBlank() },
            ).joinToString(" · ")
            if (subText.isNotBlank()) {
                AppText(subText, style = Theme.Type.NumericCaption, color = Theme.Colors.MediaSecondary, maxLines = 1)
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlayerChip("-15s", { onSeekDelta(-15_000L) })
                PlayerChip(
                    if (isPlayingTv) "电视暂停" else "电视播放",
                    if (isPlayingTv) onPause else onPlay,
                    selected = true,
                )
                PlayerChip("+15s", { onSeekDelta(15_000L) })
                PlayerChip("遥控面板", onOpenPanel)
                PlayerChip("退出", onDisconnect)
            }
        }
    }
}
