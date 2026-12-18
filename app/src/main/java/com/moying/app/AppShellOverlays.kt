package com.moying.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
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
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Stable
internal class ToastHostState {
    var message by mutableStateOf<String?>(null)
        private set
    var lastText by mutableStateOf("")
        private set
    var undo by mutableStateOf<(() -> Unit)?>(null)
        private set
    var lastUndo by mutableStateOf<(() -> Unit)?>(null)
        private set
    var version by mutableIntStateOf(0)
        private set

    fun show(text: String) {
        undo = null
        lastUndo = null
        lastText = text
        message = text
        version++
    }

    fun showUndo(text: String, action: () -> Unit) {
        lastText = text
        message = text
        undo = action
        lastUndo = action
        version++
    }

    fun dismiss() {
        undo = null
        message = null
    }
}

@Composable
internal fun AppToastOverlay(
    toastHost: ToastHostState,
    hidden: Boolean,
    reducedMotion: Boolean,
    bottomPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val current = toastHost.message
    val undo = toastHost.undo
    val token = toastHost.version
    val undoCountdown = remember { Animatable(1f) }
    LaunchedEffect(token, current) {
        if (current != null) {
            if (undo != null) {
                undoCountdown.snapTo(1f)
                undoCountdown.animateTo(0f, tween(5_000, easing = LinearEasing))
                if (toastHost.version == token) toastHost.dismiss()
            } else {
                delay(2_200L)
                if (toastHost.version == token) toastHost.dismiss()
            }
        }
    }
    AnimatedVisibility(
        visible = !hidden && current != null,
        modifier = modifier.imePadding().padding(horizontal = Theme.Space.Page).padding(bottom = bottomPadding),
        enter = fadeIn(AppleMotion.floatSnappy(reducedMotion)) +
            slideInVertically(AppleMotion.offsetSnappy(reducedMotion)) { it / 2 } +
            scaleIn(initialScale = 0.92f, animationSpec = AppleMotion.floatSnappy(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) +
            slideOutVertically(AppleMotion.offsetSnappy(reducedMotion)) { it / 2 } +
            scaleOut(targetScale = 0.94f, animationSpec = AppleMotion.floatSnappy(reducedMotion)),
    ) {
        val toastShape = RoundedCornerShape(Theme.Radius.Pill)
        val activeUndo = undo ?: toastHost.lastUndo
        AmbientGlassSurface(
            modifier = Modifier.widthIn(max = 420.dp),
            shape = toastShape,
            lightResponse = false,
            style = CatalogGlassStyle.SCROLL,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AppText(
                    toastHost.lastText,
                    style = Theme.Type.Caption,
                    color = Theme.Colors.Text,
                    modifier = Modifier.weight(1f, fill = false).padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small),
                )
                if (activeUndo != null) {
                    val ringAccent = Theme.Colors.Accent
                    val ringTrack = Theme.Colors.Accent.copy(alpha = 0.24f)
                    Row(
                        modifier = Modifier.hapticClickable { activeUndo(); toastHost.dismiss() }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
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

/** 柔和底部滚动边缘渐隐（Scroll Edge Effect）：位于 PageBackdropHost 内，使底栏液态玻璃采样到柔化后的内容，清晰可读又保留通透感。 */
@Composable
internal fun BottomNavigationScrim(dark: Boolean, modifier: Modifier = Modifier) {
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val tint = if (dark) Color.Black else Theme.Colors.Background
    Box(
        modifier.height(navBottom + Theme.Size.NavHeight + 24.dp)
            .background(
                Brush.verticalGradient(
                    0f to Color.Transparent,
                    .52f to tint.copy(alpha = if (dark) .18f else .14f),
                    1f to tint.copy(alpha = if (dark) .36f else .26f),
                ),
            ),
    )
}

/** 同窗口海报长按液态玻璃快捷菜单（直接折射主窗口壁纸背景，避免独立 Dialog 跨窗口闪屏）。 */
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
    AnimatedVisibility(
        visible = quickMenuVisible,
        modifier = modifier,
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)),
        exit = fadeOut(AppleMotion.floatSmooth(reducedMotion)),
    ) {
        val scrimInteraction = remember { MutableInteractionSource() }
        Box(
            Modifier.fillMaxSize()
                .background(Theme.Appearance.PanelScrim)
                .clickable(interactionSource = scrimInteraction, indication = null, onClick = onDismiss)
                .safeDrawingPadding()
                .padding(horizontal = Theme.Space.XLarge, vertical = Theme.Space.Large),
            contentAlignment = Alignment.Center,
        ) {
            displayedQuickMovie?.let { target ->
                val fav = repository.isFavorite(target.id)
                val shape = RoundedCornerShape(Theme.Appearance.PanelRadius)
                val cardInteraction = remember { MutableInteractionSource() }
                val cardWash = if (Theme.isDark) Color(0xFF141822).copy(alpha = 0.34f) else Color(0xFFFAFAFA).copy(alpha = 0.50f)
                CompositionLocalProvider(LocalGlassTuning provides appearance.glassTuningState(GlassArea.PANELS)) {
                    AmbientGlassSurface(
                        Modifier.widthIn(max = 420.dp).fillMaxWidth()
                            .clickable(interactionSource = cardInteraction, indication = null) {},
                        shape = shape,
                        lightResponse = false,
                        style = CatalogGlassStyle.OSHIN_PANEL,
                        surfaceOverlay = { outline -> drawOutline(outline, cardWash) },
                    ) {
                        Column(
                            Modifier.verticalScroll(rememberScrollState()).padding(Theme.Space.XLarge),
                            verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                        ) {
                            Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium)) {
                                AssetImage(
                                    target.poster, target.title,
                                    Modifier.width(52.dp).aspectRatio(Theme.Size.CoverAspect).clip(RoundedCornerShape(Theme.Radius.Poster)),
                                )
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Theme.Space.Tiny)) {
                                    AppText(target.title, style = Theme.Type.Section, maxLines = 3)
                                    val meta = listOf(target.year, target.genres, target.status).filter { it.isNotBlank() }.joinToString(" · ")
                                    if (meta.isNotBlank()) AppText(meta, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 1)
                                }
                                IconAction("关闭菜单", Theme.IconPaths.Close, onDismiss)
                            }
                            QuickActionMenuRow(
                                label = "立即播放",
                                iconPath = Theme.IconPaths.Play,
                                primary = true,
                                filledIcon = true,
                            ) {
                                onDismiss()
                                onPlay(target)
                            }
                            if (onDetails != null) {
                                QuickActionMenuRow(
                                    label = "查看影片详情",
                                    iconPath = Theme.IconPaths.Library,
                                ) {
                                    onDismiss()
                                    onDetails(target)
                                }
                            }
                            QuickActionMenuRow(
                                label = if (fav) "取消收藏" else "加入收藏",
                                iconPath = Theme.IconPaths.Bookmark,
                                filledIcon = fav,
                            ) {
                                repository.setFavorite(target, !fav)
                                onDismiss()
                            }
                            if (onManageCollections != null) {
                                QuickActionMenuRow(
                                    label = "片库分组 / 收藏夹",
                                    iconPath = Theme.IconPaths.Download,
                                ) {
                                    onDismiss()
                                    onManageCollections(target)
                                }
                            }
                            if (repository.sources.any { it.id != homeState.sourceId }) {
                                QuickActionMenuRow(
                                    label = "在其他片源搜索《${target.title}》",
                                    iconPath = Theme.IconPaths.Search,
                                ) {
                                    onDismiss()
                                    homeState.recordSearchHistory(target.title)
                                    homeState.setQuery(target.title)
                                    homeState.searchOtherSources(repository)
                                }
                            }
                            if (onNotInterested != null) {
                                QuickActionMenuRow(
                                    label = "不感兴趣（减少此类推荐）",
                                    iconPath = Theme.IconPaths.Close,
                                ) {
                                    onDismiss()
                                    onNotInterested(target)
                                }
                            }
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
)

@Stable
internal class ConfirmDialogHostState {
    private var activeToken: Any? = null
    var active by mutableStateOf<ConfirmDialogRequest?>(null)
        private set

    fun show(token: Any, request: ConfirmDialogRequest) {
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
 * 托管在主窗口层级内，直接实时折射 LocalAmbientBackdrop，配合中空深投影、柔化高光、
 * 深色 BlendMode.Plus 辅助文案与 LiquidButton 胶囊动作键。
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
        val dimColor = if (isDark) Color(0xFF121212).copy(alpha = 0.56f) else Color(0xFF29293A).copy(alpha = 0.24f)
        val containerWash = if (isDark) Color(0xFF141822).copy(alpha = 0.36f) else Color(0xFFFAFAFA).copy(alpha = 0.52f)
        val dialogShape = RoundedCornerShape(32.dp)
        val scrimInteraction = remember { MutableInteractionSource() }
        val cardInteraction = remember { MutableInteractionSource() }
        Box(
            Modifier
                .fillMaxSize()
                .background(dimColor)
                .clickable(interactionSource = scrimInteraction, indication = null, onClick = request.onDismiss)
                .safeDrawingPadding()
                .padding(horizontal = Theme.Space.XXLarge, vertical = Theme.Space.Large),
            contentAlignment = Alignment.Center,
        ) {
            CompositionLocalProvider(LocalGlassTuning provides appearance.glassTuningState(GlassArea.PANELS)) {
                AmbientGlassSurface(
                    modifier = Modifier
                        .widthIn(max = 400.dp)
                        .fillMaxWidth()
                        .clickable(interactionSource = cardInteraction, indication = null) {},
                    shape = dialogShape,
                    lightResponse = false,
                    style = CatalogGlassStyle.OSHIN_PANEL,
                    shadow = {
                        LiquidGlassShadow(
                            radius = 28.dp,
                            offset = DpOffset(0.dp, 6.dp),
                            color = Color.Black.copy(alpha = if (isDark) 0.46f else 0.18f),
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
                            color = if (isDark) Theme.Colors.Text.copy(alpha = 0.78f) else Theme.Colors.Secondary,
                        )
                        if (!request.secondaryNote.isNullOrBlank()) {
                            AppText(request.secondaryNote, style = Theme.Type.Caption, color = Theme.Colors.Muted)
                        }
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            ActionButton("取消", request.onDismiss, Modifier.weight(Theme.Size.Weight), primary = false)
                            ActionButton(
                                request.confirmLabel,
                                request.onConfirm,
                                Modifier.weight(Theme.Size.Weight),
                                enabled = request.confirmEnabled,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickActionMenuRow(
    label: String,
    iconPath: String,
    primary: Boolean = false,
    filledIcon: Boolean = false,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(Theme.Radius.Control)
    val fill = if (primary) Theme.Colors.Accent else Theme.Glass.FieldFill
    val contentColor = if (primary) Theme.Colors.OnAccent else Theme.Colors.Text
    val iconColor = if (primary) Theme.Colors.OnAccent else Theme.Colors.Accent
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = Theme.Size.Touch)
            .clip(shape)
            .background(fill)
            .border(
                Theme.Space.Hairline,
                if (primary) Color.White.copy(alpha = 0.22f) else Theme.Colors.Border.copy(alpha = 0.45f),
                shape,
            )
            .hapticClickable(onClick = onClick)
            .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
    ) {
        AppIcon(iconPath, Modifier.size(18.dp), tint = iconColor, filled = filledIcon)
        AppText(label, style = Theme.Type.Label, color = contentColor, maxLines = 1, modifier = Modifier.weight(1f))
    }
}
