package com.moying.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal data class ToastEntry(
    val id: Int,
    val text: String,
    val undo: (() -> Unit)? = null,
)

/** 识别破坏性确认按钮文案（删除/清空/移除/重置/恢复），自动应用警示红液态玻璃主色防止误操作。 */
internal fun isDestructiveConfirmLabel(label: String): Boolean {
    val clean = label.trim()
    return clean.contains("删除") || clean.contains("清空") || clean.contains("移除") ||
        clean.contains("重置") || clean.contains("恢复")
}

internal enum class ContextMenuArrangement {
    STACKED_VERTICAL,
    SIDE_BY_SIDE_HORIZONTAL,
}

/** 根据窗口宽高决定长按上下文菜单排版：手机浅横屏改为「左海报右菜单」并列，杜绝小高度裁切底部选项。 */
internal fun resolveContextMenuArrangement(widthDp: Int, heightDp: Int): ContextMenuArrangement =
    if (heightDp < 540 && widthDp > heightDp) ContextMenuArrangement.SIDE_BY_SIDE_HORIZONTAL
    else ContextMenuArrangement.STACKED_VERTICAL

/**
 * 智能多条队列 Toast 状态机：
 * - 重复相同文案仅刷新计时，绝不重复堆叠；
 * - 带撤销动作的高优先级 Toast 立即插队呈现，避免防误操作窗口被普通提示阻塞；
 * - 退出动画期保留 `displayed` 快照，彻底消除退出第 1 帧「撤销」按钮闪失。
 */
@Stable
internal class ToastHostState(private val maxQueued: Int = 4) {
    private val queue = ArrayDeque<ToastEntry>()
    private var nextId = 0

    var current by mutableStateOf<ToastEntry?>(null)
        private set
    var displayed by mutableStateOf<ToastEntry?>(null)
        private set
    var pendingCount by mutableIntStateOf(0)
        private set

    val message: String? get() = current?.text
    val version: Int get() = current?.id ?: 0

    fun show(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val active = current
        if (active == null) {
            val entry = ToastEntry(++nextId, clean)
            current = entry
            displayed = entry
            return
        }
        if (active.text == clean && active.undo == null) {
            val refreshed = ToastEntry(++nextId, clean)
            current = refreshed
            displayed = refreshed
            return
        }
        if (queue.lastOrNull()?.text == clean && queue.lastOrNull()?.undo == null) return
        if (queue.size >= maxQueued) {
            queue.removeFirst()
        }
        queue.addLast(ToastEntry(++nextId, clean))
        pendingCount = queue.size
    }

    fun showUndo(text: String, action: () -> Unit) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val entry = ToastEntry(++nextId, clean, undo = action)
        current = entry
        displayed = entry
    }

    fun dismiss() {
        val next = queue.removeFirstOrNull()
        pendingCount = queue.size
        current = next
        if (next != null) {
            displayed = next
        }
    }
}

@Composable
internal fun AppToastOverlay(
    toastHost: ToastHostState,
    hidden: Boolean,
    reducedMotion: Boolean,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
    glassEnabled: Boolean = true,
) {
    val active = toastHost.current
    val token = active?.id ?: 0
    val undoCountdown = remember { Animatable(1f) }
    val dragOffset = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val swipeDismissPx = with(density) { 32.dp.toPx() }
    val swipeFlickVelPx = with(density) { 560.dp.toPx() }

    LaunchedEffect(token, active != null) {
        dragOffset.snapTo(0f)
        if (active != null) {
            if (active.undo != null) {
                undoCountdown.snapTo(1f)
                undoCountdown.animateTo(0f, tween(5_000, easing = LinearEasing))
                if (toastHost.current?.id == token) toastHost.dismiss()
            } else {
                delay(2_200L)
                if (toastHost.current?.id == token) toastHost.dismiss()
            }
        }
    }

    AnimatedVisibility(
        visible = !hidden && active != null,
        modifier = modifier
            .imePadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = bottomPadding),
        enter = fadeIn(AppleMotion.floatSnappy(reducedMotion)) +
            slideInVertically(AppleMotion.offsetSnappy(reducedMotion)) { it / 2 } +
            scaleIn(initialScale = 0.92f, animationSpec = AppleMotion.floatBouncy(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) +
            slideOutVertically(AppleMotion.offsetSnappy(reducedMotion)) { it / 2 } +
            scaleOut(targetScale = 0.94f, animationSpec = AppleMotion.floatSnappy(reducedMotion)),
    ) {
        val shown = active ?: toastHost.displayed ?: return@AnimatedVisibility
        val toastShape = RoundedCornerShape(Theme.Radius.Pill)
        val veilColor = if (Theme.isDark) Color.Black.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.30f)
        val dragState = rememberDraggableState { delta ->
            val next = (dragOffset.value + delta).coerceAtLeast(-10f)
            scope.launch { dragOffset.snapTo(next) }
        }
        PageBackdropGlassSurface(
            modifier = Modifier
                .widthIn(max = 420.dp)
                .graphicsLayer {
                    translationY = dragOffset.value
                    alpha = (1f - (dragOffset.value / (swipeDismissPx * 2.8f)).coerceIn(0f, 0.7f))
                }
                .draggable(
                    state = dragState,
                    orientation = Orientation.Vertical,
                    onDragStopped = { velocity ->
                        if (dragOffset.value >= swipeDismissPx || velocity >= swipeFlickVelPx) {
                            toastHost.dismiss()
                        } else {
                            scope.launch {
                                dragOffset.animateTo(0f, spring(Spring.DampingRatioNoBouncy, 480f))
                            }
                        }
                    },
                ),
            cornerRadius = Theme.Radius.Pill,
            glassEnabled = glassEnabled,
            style = CatalogGlassStyle.BOTTOM_TABS,
        ) {
            Row(
                Modifier.clip(toastShape).background(veilColor),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppText(
                    shown.text,
                    style = Theme.Type.Caption,
                    color = Theme.Colors.Text,
                    modifier = Modifier.weight(1f, fill = false)
                        .padding(
                            start = Theme.Space.Large,
                            end = if (shown.undo != null || toastHost.pendingCount > 0) Theme.Space.Small else Theme.Space.Large,
                            top = Theme.Space.Small + 2.dp,
                            bottom = Theme.Space.Small + 2.dp,
                        ),
                )
                if (toastHost.pendingCount > 0 && shown.undo == null) {
                    Box(
                        Modifier.padding(end = Theme.Space.Medium)
                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                            .background(Theme.Colors.AccentSurface)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    ) {
                        AppText("+${toastHost.pendingCount}", style = Theme.Type.NumericMicro, color = Theme.Colors.Accent)
                    }
                }
                shown.undo?.let { undoAction ->
                    val ringAccent = Theme.Colors.Accent
                    val ringTrack = Theme.Colors.Accent.copy(alpha = 0.24f)
                    Box(
                        Modifier.width(Theme.Space.Hairline).height(18.dp)
                            .background(Theme.Colors.Border.copy(alpha = 0.5f)),
                    )
                    Row(
                        modifier = Modifier.hapticClickable {
                            undoAction()
                            toastHost.dismiss()
                        }.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Canvas(Modifier.size(14.dp)) {
                            val stroke = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round)
                            drawArc(ringTrack, startAngle = 0f, sweepAngle = 360f, useCenter = false, style = stroke)
                            drawArc(
                                ringAccent,
                                startAngle = -90f,
                                sweepAngle = 360f * undoCountdown.value.coerceIn(0f, 1f),
                                useCenter = false,
                                style = stroke,
                            )
                        }
                        AppText("撤销", style = Theme.Type.Label, color = ringAccent)
                    }
                }
            }
        }
    }
}

@Stable
internal class SleepTimerState(
    initialMinutes: Int? = null,
    initialRemainingSec: Int? = null,
) {
    var minutes by mutableStateOf(initialMinutes)
        private set
    var remainingSec by mutableStateOf(initialRemainingSec)
        internal set

    // 仅在显示的分钟文案变化时通知订阅者，屏蔽每秒倒计时向根部传播重组。
    val label by derivedStateOf {
        val currentMinutes = minutes
        val remaining = remainingSec
        when {
            currentMinutes == 0 -> "本集"
            remaining != null && remaining > 0 -> "${((remaining + 59) / 60).coerceAtLeast(1)}m"
            else -> null
        }
    }

    fun select(nextMinutes: Int?) {
        minutes = nextMinutes
        remainingSec = if (nextMinutes != null && nextMinutes > 0) nextMinutes * 60 else null
    }

    fun clear() {
        minutes = null
        remainingSec = null
    }

    companion object {
        val Saver = androidx.compose.runtime.saveable.listSaver<SleepTimerState, Int?>(
            save = { listOf(it.minutes, it.remainingSec) },
            restore = { SleepTimerState(it.getOrNull(0), it.getOrNull(1)) },
        )
    }
}

/** 独立倒计时叶节点：每秒仅重组自身，不触发 MoyingApp 整树重组。 */
@Composable
internal fun SleepTimerTicker(
    state: SleepTimerState,
    onExpired: () -> Unit,
) {
    val latestOnExpired by rememberUpdatedState(onExpired)
    val remaining = state.remainingSec
    LaunchedEffect(remaining) {
        if (remaining == null) return@LaunchedEffect
        if (remaining <= 0) {
            state.clear()
            latestOnExpired()
            return@LaunchedEffect
        }
        delay(1_000L)
        if (state.remainingSec == remaining) {
            state.remainingSec = remaining - 1
        }
    }
}

/** 独立播放状态桥接叶节点：仅在播放/缓冲/画幅变化时同步窗口常亮与画中画参数，不触发主界面根部重组。 */
@Composable
internal fun PlaybackWindowBridge(
    controller: PlayerController,
    playerActive: Boolean,
    autoPipOnLeave: Boolean,
    floatingActive: Boolean,
    panelsActive: Boolean,
    movieId: String,
    movieTitle: String,
    accentArgb: Int,
    onSync: (
        keepAwake: Boolean,
        wantAutoPip: Boolean,
        aspect: Float,
        movieId: String,
        movieTitle: String,
        accentArgb: Int,
        hwKeys: Boolean,
    ) -> Unit,
) {
    val playing = controller.isPlaying
    val buffering = controller.isBuffering
    val aspect = controller.videoAspectRatio ?: Theme.Size.VideoAspect
    val keepAwake = playerActive && (playing || buffering)
    val wantAutoPip = autoPipOnLeave && playerActive && (playing || buffering) && !floatingActive
    val hwKeys = playerActive && !panelsActive
    SideEffect {
        onSync(keepAwake, wantAutoPip, aspect, movieId, movieTitle, accentArgb, hwKeys)
    }
}

/**
 * ColorOS 17 渐进滚动边缘渐隐（AppBarBlurParams 非线性 6 停靠点曲线）：
 * - 位于 PageBackdropHost 内，使底栏液态玻璃采样到丝滑隐入的柔化内容，保留真实折射又杜绝底栏下方文字杂乱穿帮；
 * - 纸媒/版画风格（墨映周刊/印样/入场券）底栏无需实景折射，采用更干爽的纸底渐隐收口，杜绝底部辅助字与搜索按钮打架。
 */
@Composable
internal fun BottomNavigationScrim(dark: Boolean, modifier: Modifier = Modifier) {
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val usesPrint = Theme.stylePack.usesPrintNavigation
    val tint = if (usesPrint || !dark) Theme.Colors.Background else Color.Black
    val maxAlpha = when {
        usesPrint -> if (dark) 0.84f else 0.90f
        dark -> 0.56f
        else -> 0.52f
    }
    val extraHeight = if (usesPrint) 34.dp else 30.dp
    val midPos = if (usesPrint) 0.42f else 0.40f
    val midAlpha = if (usesPrint) 0.66f else 0.64f
    val brush = remember(tint, maxAlpha, midPos, midAlpha) {
        buildProgressiveEdgeBrush(
            baseColor = tint,
            maxAlpha = maxAlpha,
            fromTopToBottom = false,
            midPos = midPos,
            midAlpha = midAlpha,
        )
    }
    Box(
        modifier
            .height(navBottom + Theme.Size.NavHeight + extraHeight)
            .background(brush),
    )
}

/**
 * iOS 26 Context Menu 风格海报长按悬浮菜单：
 * - 底层整页配合 GPU 高斯景深虚化 + 压暗遮罩聚焦视线；
 * - 上方为微放大悬浮的影片预览卡片（支持直点查看详情），下方（或手机浅横屏右侧）紧贴分离式液态玻璃菜单，
 *   行间以 0.5dp 柔光细线分隔，非推荐页自动隐藏「不感兴趣」，危险项红显分组隔离。
 */
@Composable
internal fun MovieQuickActionOverlay(
    quickActionMovie: Movie?,
    fullscreen: Boolean,
    inPipMode: Boolean,
    reducedMotion: Boolean,
    appearance: AppAppearanceState,
    repository: TvBoxMovieRepository,
    homeState: HomeState,
    onDismiss: () -> Unit,
    onPlay: (Movie) -> Unit,
    onDetails: ((Movie) -> Unit)? = null,
    onManageCollections: ((Movie) -> Unit)? = null,
    onNotInterested: ((Movie) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var displayedQuickMovie by remember { mutableStateOf<Movie?>(null) }
    LaunchedEffect(quickActionMovie) { quickActionMovie?.let { displayedQuickMovie = it } }
    BackHandler(enabled = !inPipMode && quickActionMovie != null, onBack = onDismiss)
    val quickMenuVisible = !fullscreen && !inPipMode && quickActionMovie != null && displayedQuickMovie != null
    val windowLayout = LocalWindowLayout.current
    val arrangement = resolveContextMenuArrangement(windowLayout.widthDp, windowLayout.heightDp)

    AnimatedVisibility(
        visible = quickMenuVisible,
        modifier = modifier,
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)),
    ) {
        val scrimInteraction = remember { MutableInteractionSource() }
        val scrimColor = if (Theme.isDark) Color.Black.copy(alpha = 0.48f) else Color(0xFF141824).copy(alpha = 0.26f)
        Box(
            Modifier.fillMaxSize()
                .background(scrimColor)
                .clickable(interactionSource = scrimInteraction, indication = null, onClick = onDismiss)
                .safeDrawingPadding()
                .padding(horizontal = Theme.Space.XLarge, vertical = Theme.Space.Large),
            contentAlignment = Alignment.Center,
        ) {
            displayedQuickMovie?.let { target ->
                val fav = repository.isFavorite(target.id)
                val historyRec = repository.historyFor(target.id)
                val scoreText = PosterBadgePolicy.displayPosterScore(target.score)
                val statusText = PosterBadgePolicy.displayPosterStatus(target.status)
                val metaText = listOf(target.year, target.region, target.genres, statusText)
                    .filter { it.isNotBlank() }.joinToString(" · ")
                val previewShape = RoundedCornerShape(24.dp)
                val menuShape = RoundedCornerShape(22.dp)
                val previewInteraction = remember { MutableInteractionSource() }
                val menuInteraction = remember { MutableInteractionSource() }
                val glassWash = if (Theme.isDark) Color(0xFF141822).copy(alpha = 0.44f) else Color(0xFFFAFAFA).copy(alpha = 0.62f)
                val hasMultiSource = repository.sources.any { it.id != homeState.sourceId }

                val previewCard: @Composable (Modifier) -> Unit = { previewMod ->
                    AmbientGlassSurface(
                        previewMod
                            .appleFloatingShadow(previewShape, elevation = 24.dp)
                            .clickable(interactionSource = previewInteraction, indication = null) {
                                onDismiss()
                                if (onDetails != null) onDetails(target) else onPlay(target)
                            },
                        shape = previewShape,
                        lightResponse = false,
                        style = CatalogGlassStyle.OSHIN_PANEL,
                        surfaceOverlay = { outline -> drawOutline(outline, glassWash) },
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(Theme.Space.Large),
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Large),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                Modifier.width(74.dp)
                                    .aspectRatio(Theme.Size.CoverAspect)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(Theme.Colors.PosterFallback)
                                    .border(Theme.Space.Hairline, Color.White.copy(alpha = 0.24f), RoundedCornerShape(14.dp)),
                            ) {
                                AssetImage(target.poster, target.title, Modifier.fillMaxSize())
                                if (scoreText.isNotBlank()) {
                                    Box(
                                        Modifier.align(Alignment.TopStart)
                                            .padding(4.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(Color(0xB8090C12))
                                            .padding(horizontal = 5.dp, vertical = 1.dp),
                                    ) {
                                        AppText("★ $scoreText", style = Theme.Type.NumericMicro, color = Color(0xFFFFD166))
                                    }
                                }
                            }
                            Column(
                                Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                AppText(target.title, style = Theme.Type.Section, maxLines = 2)
                                if (metaText.isNotBlank()) {
                                    AppText(metaText, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 2)
                                }
                                if (historyRec != null) {
                                    val display = resolveHistoryDisplayState(historyRec, target.episodeCount)
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        AppText(
                                            "上次看到 ${episodeLabel(target, historyRec.displayEpisode)} · ${formatTime(historyRec.positionMillis)}",
                                            style = Theme.Type.NumericMicro,
                                            color = Theme.Colors.Accent,
                                            maxLines = 1,
                                        )
                                        ThinProgressFraction(display.visualProgress)
                                    }
                                } else {
                                    AppText(
                                        if (onDetails != null) "轻点卡片查看完整详情" else "轻点卡片立即开始播放",
                                        style = Theme.Type.Micro,
                                        color = Theme.Colors.Muted,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    }
                }

                val menuPlatter: @Composable (Modifier) -> Unit = { menuMod ->
                    AmbientGlassSurface(
                        menuMod
                            .appleFloatingShadow(menuShape, elevation = 18.dp)
                            .clickable(interactionSource = menuInteraction, indication = null) {},
                        shape = menuShape,
                        lightResponse = false,
                        style = CatalogGlassStyle.OSHIN_PANEL,
                        surfaceOverlay = { outline -> drawOutline(outline, glassWash) },
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            val playLabel = if (historyRec != null) {
                                "继续播放 · ${episodeLabel(target, historyRec.displayEpisode)}"
                            } else "立即播放"
                            ContextMenuActionRow(
                                label = playLabel,
                                iconPath = Theme.IconPaths.Play,
                                accentHighlight = true,
                                filledIcon = true,
                            ) {
                                onDismiss()
                                onPlay(target)
                            }
                            if (onDetails != null) {
                                ContextMenuDivider()
                                ContextMenuActionRow(
                                    label = "查看影片详情",
                                    iconPath = Theme.IconPaths.Library,
                                ) {
                                    onDismiss()
                                    onDetails(target)
                                }
                            }
                            ContextMenuDivider()
                            ContextMenuActionRow(
                                label = if (fav) "取消收藏" else "加入收藏",
                                iconPath = Theme.IconPaths.Bookmark,
                                accentHighlight = fav,
                                filledIcon = fav,
                            ) {
                                repository.setFavorite(target, !fav)
                                onDismiss()
                            }
                            if (onManageCollections != null) {
                                ContextMenuDivider()
                                ContextMenuActionRow(
                                    label = "片库分组 / 收藏夹",
                                    iconPath = Theme.IconPaths.Download,
                                ) {
                                    onDismiss()
                                    onManageCollections(target)
                                }
                            }
                            if (hasMultiSource) {
                                ContextMenuDivider()
                                ContextMenuActionRow(
                                    label = "在其他片源搜索同名影片",
                                    iconPath = Theme.IconPaths.Search,
                                ) {
                                    onDismiss()
                                    homeState.recordSearchHistory(target.title)
                                    homeState.setQuery(target.title)
                                    homeState.searchOtherSources(repository)
                                }
                            }
                            if (onNotInterested != null) {
                                Box(
                                    Modifier.fillMaxWidth().height(6.dp)
                                        .background(Theme.Colors.Border.copy(alpha = if (Theme.isDark) 0.26f else 0.34f)),
                                )
                                ContextMenuActionRow(
                                    label = "不感兴趣（减少此类推荐）",
                                    iconPath = Theme.IconPaths.Close,
                                    destructive = true,
                                ) {
                                    onDismiss()
                                    onNotInterested(target)
                                }
                            }
                        }
                    }
                }

                CompositionLocalProvider(LocalGlassTuning provides appearance.glassTuningState(GlassArea.PANELS)) {
                    if (arrangement == ContextMenuArrangement.SIDE_BY_SIDE_HORIZONTAL) {
                        Row(
                            Modifier
                                .widthIn(max = 680.dp)
                                .fillMaxWidth()
                                .animateEnterExit(
                                    enter = scaleIn(
                                        initialScale = 0.90f,
                                        animationSpec = AppleMotion.floatBouncy(reducedMotion),
                                    ),
                                    exit = scaleOut(
                                        targetScale = 0.94f,
                                        animationSpec = AppleMotion.floatSnappy(reducedMotion),
                                    ),
                                ),
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            previewCard(Modifier.weight(0.95f).verticalScroll(rememberScrollState()))
                            menuPlatter(Modifier.weight(1.05f).verticalScroll(rememberScrollState()))
                        }
                    } else {
                        Column(
                            Modifier
                                .widthIn(max = 340.dp)
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .animateEnterExit(
                                    enter = scaleIn(
                                        initialScale = 0.88f,
                                        transformOrigin = TransformOrigin(0.5f, 0.38f),
                                        animationSpec = AppleMotion.floatBouncy(reducedMotion),
                                    ),
                                    exit = scaleOut(
                                        targetScale = 0.93f,
                                        animationSpec = AppleMotion.floatSnappy(reducedMotion),
                                    ),
                                ),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            previewCard(Modifier.fillMaxWidth())
                            menuPlatter(Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }
}

internal data class ConfirmDialogRequest(
    val title: String,
    val body: String,
    val confirmLabel: String,
    val onDismiss: () -> Unit,
    val onConfirm: () -> Unit,
    val secondaryNote: String? = null,
    val confirmEnabled: Boolean = true,
    val destructive: Boolean = isDestructiveConfirmLabel(confirmLabel),
    val dismissLabel: String = "取消",
    val onDismissButton: (() -> Unit)? = null,
)

@Stable
internal class ConfirmDialogHostState {
    private var activeToken: Any? = null
    var active by mutableStateOf<ConfirmDialogRequest?>(null)
        private set

    fun show(token: Any, request: ConfirmDialogRequest) {
        val prev = active
        if (activeToken === token && prev != null &&
            prev.title == request.title &&
            prev.body == request.body &&
            prev.confirmLabel == request.confirmLabel &&
            prev.secondaryNote == request.secondaryNote &&
            prev.confirmEnabled == request.confirmEnabled &&
            prev.destructive == request.destructive &&
            prev.dismissLabel == request.dismissLabel
        ) {
            return
        }
        activeToken = token
        active = request
    }

    fun dismiss(token: Any) {
        if (activeToken === token) {
            activeToken = null
            active = null
        }
    }
}

internal val LocalConfirmDialogHost = staticCompositionLocalOf<ConfirmDialogHostState?> { null }

/**
 * 复刻 Kyant0/AndroidLiquidGlass Catalog 的 LiquidDialog：
 * 托管在主窗口层级内，配合底景景深虚化、阻尼弹簧缩放入场、中空深投影与危险操作红显，
 * 并在小高度横屏与大字号下自动启用安全区与垂直滚动保护。
 */
@Composable
internal fun LiquidConfirmDialogOverlay(
    host: ConfirmDialogHostState,
    reducedMotion: Boolean,
    appearance: AppAppearanceState,
    modifier: Modifier = Modifier,
) {
    var displayed by remember { mutableStateOf<ConfirmDialogRequest?>(null) }
    val current = host.active
    LaunchedEffect(current) { if (current != null) displayed = current }
    BackHandler(enabled = current != null) { current?.onDismiss?.invoke() }

    AnimatedVisibility(
        visible = current != null && displayed != null,
        modifier = modifier,
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)),
    ) {
        val request = current ?: displayed ?: return@AnimatedVisibility
        val isDark = Theme.isDark
        val dimColor = if (isDark) Color(0xFF0C0E14).copy(alpha = 0.56f) else Color(0xFF1A1D28).copy(alpha = 0.28f)
        val containerWash = if (isDark) Color(0xFF141822).copy(alpha = 0.44f) else Color(0xFFFAFAFA).copy(alpha = 0.62f)
        val dialogShape = RoundedCornerShape(30.dp)
        val scrimInteraction = remember { MutableInteractionSource() }
        val cardInteraction = remember { MutableInteractionSource() }
        Box(
            Modifier
                .fillMaxSize()
                .background(dimColor)
                .clickable(interactionSource = scrimInteraction, indication = null, onClick = request.onDismiss)
                .safeDrawingPadding()
                .imePadding()
                .padding(horizontal = Theme.Space.XXLarge, vertical = Theme.Space.Large),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalGlassTuning provides appearance.glassTuningState(GlassArea.PANELS)) {
                AmbientGlassSurface(
                    modifier = Modifier
                        .widthIn(max = 400.dp)
                        .fillMaxWidth()
                        .animateEnterExit(
                            enter = scaleIn(
                                initialScale = 0.90f,
                                animationSpec = AppleMotion.floatBouncy(reducedMotion),
                            ),
                            exit = scaleOut(
                                targetScale = 0.94f,
                                animationSpec = AppleMotion.floatSnappy(reducedMotion),
                            ),
                        )
                        .clickable(interactionSource = cardInteraction, indication = null) {},
                    shape = dialogShape,
                    lightResponse = false,
                    style = CatalogGlassStyle.OSHIN_PANEL,
                    shadow = {
                        LiquidGlassShadow(
                            radius = 28.dp,
                            offset = DpOffset(0.dp, 6.dp),
                            color = Color.Black.copy(alpha = if (isDark) 0.48f else 0.20f),
                        )
                    },
                    innerShadow = {
                        if (isDark) null else LiquidGlassInnerShadow(
                            radius = 10.dp,
                            offset = DpOffset(0.dp, 2.5.dp),
                            color = Color.Black.copy(alpha = 0.08f),
                        )
                    },
                    surfaceOverlay = { outline ->
                        drawOutline(outline, containerWash)
                    },
                ) {
                    Column(
                        Modifier.verticalScroll(rememberScrollState()).padding(Theme.Space.XLarge),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
                    ) {
                        AppText(request.title, style = Theme.Type.Section)
                        AppText(
                            request.body,
                            style = Theme.Type.Body,
                            color = if (isDark) Theme.Colors.Text.copy(alpha = 0.80f) else Theme.Colors.Secondary,
                        )
                        if (!request.secondaryNote.isNullOrBlank()) {
                            AppText(request.secondaryNote, style = Theme.Type.Caption, color = Theme.Colors.Muted)
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            ActionButton(
                                request.dismissLabel,
                                request.onDismissButton ?: request.onDismiss,
                                Modifier.weight(Theme.Size.Weight),
                                primary = false,
                            )
                            ActionButton(
                                request.confirmLabel,
                                request.onConfirm,
                                Modifier.weight(Theme.Size.Weight),
                                enabled = request.confirmEnabled,
                                destructive = request.destructive,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContextMenuDivider() {
    Box(
        Modifier.fillMaxWidth()
            .padding(horizontal = Theme.Space.Large)
            .height(Theme.Space.Hairline)
            .background(Theme.Colors.Border.copy(alpha = if (Theme.isDark) 0.35f else 0.48f)),
    )
}

@Composable
private fun ContextMenuActionRow(
    label: String,
    iconPath: String,
    accentHighlight: Boolean = false,
    destructive: Boolean = false,
    filledIcon: Boolean = false,
    onClick: () -> Unit,
) {
    val contentColor = when {
        destructive -> Theme.Colors.Danger
        accentHighlight -> Theme.Colors.Accent
        else -> Theme.Colors.Text
    }
    val iconColor = when {
        destructive -> Theme.Colors.Danger
        accentHighlight -> Theme.Colors.Accent
        else -> Theme.Colors.Secondary
    }
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = 48.dp)
            .hapticClickable(onClick = onClick)
            .semantics {
                contentDescription = label
                role = Role.Button
            }
            .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
    ) {
        AppText(
            label,
            style = Theme.Type.Label.copy(fontWeight = if (accentHighlight) FontWeight.SemiBold else FontWeight.Medium),
            color = contentColor,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        AppIcon(iconPath, Modifier.size(18.dp), tint = iconColor, filled = filledIcon)
    }
}
