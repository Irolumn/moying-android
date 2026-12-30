package com.moying.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 视频舞台右侧液态玻璃抽屉框架（选集 / 换源 / 字幕 / 投屏 / 定时 / 片头 / 确认目标集数）。 */
@Composable
internal fun BoxScope.PlayerDrawerOverlay(
    visible: Boolean,
    activePanelName: String?,
    fullscreen: Boolean,
    stageMaxWidth: Dp,
    stageMaxHeight: Dp,
    cutoutTop: Dp,
    panelWidth: Dp,
    panelMaxHeight: Dp,
    measuredDockHeight: Dp,
    canToggleEpisodeOrder: Boolean,
    reverseEpisodes: Boolean,
    reducedMotion: Boolean,
    dismissInteractionSource: MutableInteractionSource,
    onToggleReverseEpisodes: () -> Unit,
    onDismiss: () -> Unit,
    compactFullscreenDock: Boolean = false,
    content: @Composable ColumnScope.(compactPanel: Boolean) -> Unit,
) {
    val panelControlsClearance = if (fullscreen) {
        if (measuredDockHeight > 0.dp) measuredDockHeight + 4.dp
        else Theme.Size.PlayerControlsHeight + Theme.Space.Small * 3 + if (compactFullscreenDock) 40.dp else Theme.Space.None
    } else Theme.Space.Small
    if (visible) {
        Box(
            Modifier.align(Alignment.TopStart)
                .fillMaxWidth()
                .height((stageMaxHeight - panelControlsClearance).coerceAtLeast(Theme.Space.None))
                .clickable(
                    interactionSource = dismissInteractionSource,
                    indication = null,
                    onClick = onDismiss,
                ),
        )
    }
    AnimatedVisibility(
        visible = visible,
        modifier = Modifier.align(Alignment.BottomEnd)
            .imePadding()
            .padding(end = Theme.Space.Small, bottom = panelControlsClearance),
        enter = ColorOs17Motion.popupEnter(
            reduced = reducedMotion,
            initialScale = 0.92f,
            transformOrigin = TransformOrigin(1f, 1f),
            slideOffsetY = { 16 },
        ),
        exit = ColorOs17Motion.popupExit(
            reduced = reducedMotion,
            targetScale = 0.94f,
            transformOrigin = TransformOrigin(1f, 1f),
        ),
    ) {
        val topClearance = if (fullscreen) cutoutTop + Theme.Size.PlayerStatusHeight + Theme.Space.Small
            else Theme.Space.Small
        val panelHeight = minOf(panelMaxHeight, (stageMaxHeight - panelControlsClearance - topClearance).coerceAtLeast(Theme.Space.None))
        val extraRangeRow = if (activePanelName == "选集") 44.dp else 0.dp
        val compactPanel = panelHeight < Theme.Size.PlayerPanelHeaderHeight + Theme.Size.Touch +
            Theme.Space.Small + Theme.Space.Small + extraRangeRow
        val drawerClickAbsorber = remember { MutableInteractionSource() }
        val drawerScrim = VideoOverlayTokens.DrawerScrim
        GlassSurface(
            Modifier.width(minOf(stageMaxWidth * Theme.Size.PlayerPanelFraction, panelWidth))
                .height(panelHeight)
                .clickable(interactionSource = drawerClickAbsorber, indication = null, onClick = {}),
            tint = Theme.Colors.PlayerControls,
            style = CatalogGlassStyle.OSHIN_PANEL,
            surfaceOverlay = { outline -> drawOutline(outline, drawerScrim) },
        ) {
            Column(Modifier.fillMaxSize().padding(if (compactPanel) Theme.Space.Tiny else Theme.Space.Small)) {
                if (!compactPanel) {
                    Row(Modifier.fillMaxWidth().height(Theme.Size.PlayerPanelHeaderHeight), verticalAlignment = Alignment.CenterVertically) {
                        AppText(
                            activePanelName.orEmpty(),
                            style = Theme.Type.Section,
                            color = VideoOverlayTokens.TextPrimary,
                            modifier = Modifier.weight(Theme.Size.Weight),
                        )
                        if (activePanelName == "选集" && canToggleEpisodeOrder) {
                            PlayerChip(if (reverseEpisodes) "倒序" else "正序", onToggleReverseEpisodes)
                        }
                        IconAction("关闭面板", Theme.IconPaths.Close, onDismiss, tint = VideoOverlayTokens.TextPrimary)
                    }
                }
                content(compactPanel)
            }
        }
    }
}

/** 跨线路/跨片源命名不一致时的目标集确认面板。 */
@Composable
internal fun ColumnScope.ConfirmEpisodeSwitchPanelContent(
    request: PendingEpisodeSwitch?,
    positionMillis: Long,
    inheritPosition: Boolean,
    panelColumns: Int,
    onToggleInheritPosition: () -> Unit,
) {
    if (request == null) return
    Column(Modifier.weight(Theme.Size.Weight), verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
        AppText(
            "「${request.targetName}」集数命名与当前线路不同，请先选定目标集再切换，避免串集：",
            style = Theme.Type.Caption,
            color = Theme.Colors.MediaSecondary,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
            PlayerChip(
                if (inheritPosition) "进度：继承当前 ${formatTime(positionMillis)}" else "进度：从头播放",
                onToggleInheritPosition,
                selected = inheritPosition,
            )
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(panelColumns),
            modifier = Modifier.weight(Theme.Size.Weight),
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
            verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
        ) {
            items(request.episodes, key = { it.number }) { track ->
                EpisodeCacheTile(
                    label = track.name,
                    selected = track.number == request.suggestedNumber,
                    available = true,
                    record = null,
                    downloadMode = false,
                    onPlay = { request.onConfirm(track.number, inheritPosition) },
                    onDownloadAction = {},
                    modifier = Modifier.heightIn(min = Theme.Size.Touch),
                )
            }
        }
    }
}

/** 选集抽屉内容（含分段标签与自动定位当前集）。 */
@Composable
internal fun ColumnScope.EpisodeDrawerPanelContent(
    switchNotice: String?,
    episodeRanges: List<List<Episode>>,
    selectedRangeIndex: Int,
    visibleEpisodes: List<Episode>,
    orderedEpisodes: List<Episode>,
    currentEpisodeNumber: Int,
    panelColumns: Int,
    compactPanel: Boolean,
    reverseEpisodes: Boolean,
    onToggleReverse: () -> Unit,
    downloads: Map<Int, OfflineRecord>,
    progressFor: (Episode) -> EpisodeProgress?,
    onSelectRange: (Int) -> Unit,
    onSelectEpisode: (Int) -> Unit,
    onToggleEpisodeDownload: (Episode) -> Unit,
) {
    switchNotice?.let {
        AppText(it, style = Theme.Type.Micro, color = Theme.Colors.Accent, modifier = Modifier.padding(bottom = Theme.Space.XSmall))
    }
    var cachedOnly by remember { mutableStateOf(false) }
    val cachedEpisodes = remember(orderedEpisodes, downloads) {
        completedEpisodes(orderedEpisodes, downloads)
    }
    // 在筛选期间最后一个缓存被清理，也不能把在线剧集悄悄混入已缓存结果。
    val shownEpisodes = if (cachedOnly) cachedEpisodes else visibleEpisodes
    val inlineSort = compactPanel && orderedEpisodes.size > 1
    if (episodeRanges.isNotEmpty() || cachedEpisodes.isNotEmpty() || cachedOnly || inlineSort) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = Theme.Space.XSmall)
                .heightIn(max = if (compactPanel) 36.dp else Theme.Size.Touch),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
        ) {
            if (cachedOnly) {
                PlayerChip(
                    text = "全部",
                    onClick = { cachedOnly = false },
                    modifier = Modifier.weight(1f),
                )
            } else if (episodeRanges.isNotEmpty()) {
                EpisodeRangeTabs(
                    ranges = episodeRanges,
                    selectedIndex = selectedRangeIndex,
                    onSelect = onSelectRange,
                    modifier = Modifier.weight(1f),
                )
            } else {
                AppText(
                    "共 ${orderedEpisodes.size} 集",
                    style = Theme.Type.NumericCaption,
                    color = Theme.Colors.Secondary,
                    maxLines = 1,
                    modifier = Modifier.weight(1f).padding(start = Theme.Space.Small),
                )
            }
            if (cachedEpisodes.isNotEmpty() || cachedOnly) {
                PlayerChip(
                    text = "已缓存 ${cachedEpisodes.size}",
                    onClick = { cachedOnly = !cachedOnly },
                    selected = cachedOnly,
                )
            }
            if (inlineSort) {
                IconAction(
                    label = if (reverseEpisodes) "切换至正序" else "切换至倒序",
                    path = Theme.IconPaths.Sort,
                    onClick = onToggleReverse,
                    tint = if (reverseEpisodes) VideoOverlayTokens.Accent else VideoOverlayTokens.TextPrimary,
                )
            }
        }
    }
    if (shownEpisodes.isEmpty()) {
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
            AppText(
                if (cachedOnly) "暂无已缓存剧集" else "当前线路暂无剧集",
                style = Theme.Type.Caption,
                color = Theme.Colors.Secondary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        return
    }
    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
        val gap = Theme.Space.Small
        val tileWidth = Theme.Layout.EpisodeChipWidth * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val columns = ((maxWidth + gap) / (tileWidth + gap)).toInt().coerceIn(1, panelColumns)
        val anchor = remember(shownEpisodes, currentEpisodeNumber, columns) {
            episodeGridAnchor(shownEpisodes, currentEpisodeNumber, columns)
        }
        val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = anchor)
        val currentShown = remember(shownEpisodes, currentEpisodeNumber) {
            shownEpisodes.any { it.number == currentEpisodeNumber }
        }
        // 手动切段、倒序、当前集刚缓存时重新定位。其他集下载完成时依靠稳定 key 保留阅读位置。
        LaunchedEffect(orderedEpisodes, selectedRangeIndex, cachedOnly, currentEpisodeNumber, currentShown, columns) {
            gridState.scrollToItem(anchor)
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            modifier = Modifier.fillMaxSize(),
            state = gridState,
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            items(shownEpisodes, key = { it.number }) { track ->
                EpisodeCacheTile(
                    label = track.name,
                    selected = track.number == currentEpisodeNumber,
                    available = track.url.isNotBlank(),
                    record = downloads[track.number],
                    progress = progressFor(track),
                    downloadMode = false,
                    onPlay = { onSelectEpisode(track.number) },
                    onDownloadAction = { onToggleEpisodeDownload(track) },
                    modifier = Modifier.heightIn(min = if (compactPanel) Theme.Size.PlayerPanelHeaderHeight else Theme.Size.Touch),
                )
            }
        }
    }
}

/** 换源抽屉内容（当前片源播放线路 + 同片其他源查找与切换）。 */
@Composable
internal fun ColumnScope.RouteAndSourceDrawerPanelContent(
    currentEpisode: Episode?,
    routes: List<PlaybackRoute>,
    currentRouteId: String,
    alternatives: List<Movie>,
    repository: MovieRepository,
    switchNotice: String?,
    canSwitchMovie: Boolean,
    findingSources: Boolean,
    searchedSources: Boolean,
    sourceError: String?,
    onSelectRoute: (PlaybackRoute) -> Unit,
    onFindAlternatives: () -> Unit,
    onSelectSource: (Movie) -> Unit,
) {
    val choices = remember(currentEpisode, routes) {
        routes.map { target -> target to (currentEpisode?.let { matchRouteEpisode(it, listOf(target)) } != null) }
            .sortedByDescending { it.second }
    }
    val tvBoxRepo = repository as? TvBoxMovieRepository
    val otherSources = remember(currentEpisode, alternatives, repository) {
        alternatives.map { target ->
            val matched = currentEpisode?.let { matchRouteEpisode(it, repository.getPlaybackRoutes(target.id)) } != null
            val latencyMs = tvBoxRepo?.latencyForMovieId(target.id)
            Triple(target, matched, latencyMs)
        }.sortedWith(compareByDescending<Triple<Movie, Boolean, Long?>> { it.second }.thenBy { it.third ?: Long.MAX_VALUE })
    }
    val onMedia = LocalVideoBackdrop.current != null
    val secondaryText = if (onMedia) VideoOverlayTokens.TextSecondary else Theme.Colors.Secondary
    switchNotice?.let {
        AppText(it, style = Theme.Type.Caption, color = secondaryText)
    }
    LazyColumn(
        Modifier.weight(Theme.Size.Weight),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        item { AppText("播放线路", style = Theme.Type.Caption, color = secondaryText) }
        items(choices, key = { it.first.id }) { (item, matched) ->
            val selected = item.id == currentRouteId
            val hasPlayable = item.episodes.any { it.url.isNotBlank() }
            PlayerChip(
                if (matched || selected) item.name else "${item.name} · 需选集",
                { onSelectRoute(item) },
                selected,
                enabled = hasPlayable || selected,
                glass = !onMedia,
            )
        }
        if (canSwitchMovie) {
            item {
                ActionButton(
                    if (findingSources) "正在查找…" else "查找同片其他源",
                    onFindAlternatives,
                    primary = false,
                )
            }
            items(otherSources, key = { it.first.id }) { (target, matched, latencyMs) ->
                val cleanCredit = SourceCreditFormatter.formatForDisplay(target.sourceCredit)
                val name = cleanCredit.substringAfter("片源：").substringBefore('·').trim().ifBlank { target.title }
                val hasPlayable = repository.getPlaybackRoutes(target.id).any { r -> r.episodes.any { it.url.isNotBlank() } }
                val latencyTag = latencyMs?.takeIf { it > 0L }?.let { " · ${it}ms" }.orEmpty()
                val label = if (matched) "$name$latencyTag" else "$name · 需选集$latencyTag"
                PlayerChip(
                    label,
                    { onSelectSource(target) },
                    enabled = hasPlayable,
                    glass = !onMedia,
                )
            }
            item {
                val message = sourceError ?: if (searchedSources && alternatives.isEmpty() && !findingSources) "暂未找到同名可播放片源" else null
                message?.let { AppText(it, style = Theme.Type.Micro, color = secondaryText) }
            }
        }
    }
}

/** 全屏与竖屏统一「更多设置」抽屉：收纳画面比例、静音、内核热切、定时关闭、片头与精彩书签入口，保持顶栏清爽克制。 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColumnScope.MoreSettingsPanelContent(
    appearance: AppAppearanceState?,
    scaleMode: VideoScaleMode,
    muted: Boolean,
    volumeBoost: Float = VolumeBoostSpec.Default,
    currentEngine: PlaybackEngine,
    streamInfo: VideoStreamInfo? = null,
    sleepTimerMinutes: Int?,
    sleepTimerLabel: String?,
    introSummary: String,
    bookmarkCount: Int,
    onSelectScale: (VideoScaleMode) -> Unit,
    onToggleMute: () -> Unit,
    onSelectVolumeBoost: ((Float) -> Unit)? = null,
    onSwitchEngine: (PlaybackEngine) -> Unit,
    onSelectSleepTimer: ((Int?) -> Unit)?,
    onOpenIntroSettings: () -> Unit,
    onOpenBookmarks: () -> Unit,
    engineSummary: String = "",
    streamStatus: String = "",
    onOpenAudio: (() -> Unit)? = null,
    onOpenDanmakuSettings: (() -> Unit)? = null,
    onCastFromPanel: (() -> Unit)? = null,
) {
    val onMedia = LocalVideoBackdrop.current != null
    val secondaryText = if (onMedia) VideoOverlayTokens.TextSecondary else Theme.Colors.Secondary
    Column(
        Modifier.weight(Theme.Size.Weight).fillMaxWidth().verticalScroll(rememberScrollState()).padding(Theme.Space.XSmall),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
    ) {
        if (engineSummary.isNotBlank()) {
            AppText(engineSummary, style = Theme.Type.Label,
                color = if (onMedia) VideoOverlayTokens.TextPrimary else Theme.Colors.Text)
            AppText(streamStatus, style = Theme.Type.Caption, color = secondaryText)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            onOpenAudio?.let { PlayerChip("音轨与字幕", it, glass = !onMedia) }
            onOpenDanmakuSettings?.let { PlayerChip("弹幕设置", it, glass = !onMedia) }
            onCastFromPanel?.let { PlayerChip("投屏", it, glass = !onMedia) }
        }
        if (appearance != null) PlayerGestureGuide(appearance, onMedia)
        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
            AppText("画面比例", style = Theme.Type.Caption, color = secondaryText)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
            ) {
                VideoScaleMode.entries.forEach { mode ->
                    PlayerChip(
                        text = mode.label,
                        onClick = { onSelectScale(mode) },
                        selected = mode == scaleMode,
                        glass = !onMedia,
                    )
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
            AppText("声音与解码内核", style = Theme.Type.Caption, color = secondaryText)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
            ) {
                PlayerChip(
                    text = if (muted) "静音：开" else "静音：关",
                    onClick = onToggleMute,
                    selected = muted,
                    glass = !onMedia,
                )
                PlaybackEngine.entries.forEach { engine ->
                    PlayerChip(
                        text = engine.label,
                        onClick = { if (engine != currentEngine) onSwitchEngine(engine) },
                        selected = engine == currentEngine,
                        glass = !onMedia,
                    )
                }
            }
            if (onSelectVolumeBoost != null) {
                val boostActive = volumeBoost > VolumeBoostSpec.Default + VolumeBoostSpec.ActiveEpsilon
                AppText(
                    if (boostActive) "影院音量增强 · ${formatVolumeBoostPercent(volumeBoost)}" else "影院音量增强",
                    style = Theme.Type.Micro,
                    color = if (boostActive) {
                        if (onMedia) VideoOverlayTokens.BookmarkMarker else Theme.Colors.Accent
                    } else secondaryText,
                    modifier = Modifier.padding(top = Theme.Space.XSmall),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                    verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                ) {
                    VolumeBoostSpec.Presets.forEach { preset ->
                        val selected = kotlin.math.abs(clampVolumeBoost(volumeBoost) - preset) < 0.06f
                        val label = if (preset <= VolumeBoostSpec.Default) "原声 100%" else formatVolumeBoostPercent(preset)
                        PlayerChip(
                            text = label,
                            onClick = { onSelectVolumeBoost(preset) },
                            selected = selected,
                            glass = !onMedia,
                        )
                    }
                }
            }
            if (streamInfo != null && streamInfo.hasDetails) {
                val cardShape = RoundedCornerShape(16.dp)
                val cardBg = if (onMedia) VideoOverlayTokens.CardSurfaceSubtle else Theme.Colors.Surface.copy(alpha = if (Theme.isDark) 0.34f else 0.62f)
                val cardBorder = if (onMedia) VideoOverlayTokens.Divider else Theme.Colors.Border
                val pillBg = if (onMedia) VideoOverlayTokens.CardSurface else Theme.Glass.FieldFill
                val pillText = if (onMedia) VideoOverlayTokens.TextPrimary else Theme.Colors.Text
                val premiumBg = if (onMedia) VideoOverlayTokens.BookmarkMarker.copy(alpha = 0.16f) else Theme.Colors.Accent.copy(alpha = 0.14f)
                val premiumText = if (onMedia) VideoOverlayTokens.BookmarkMarker else Theme.Colors.Accent
                Column(
                    Modifier.fillMaxWidth()
                        .padding(top = Theme.Space.XSmall)
                        .clip(cardShape)
                        .background(cardBg)
                        .border(Theme.Space.Hairline, cardBorder, cardShape)
                        .padding(horizontal = Theme.Space.Small, vertical = Theme.Space.Small),
                    verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                ) {
                    AppText("当前实测信号规格", style = Theme.Type.Micro, color = secondaryText)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        val chipShape = RoundedCornerShape(Theme.Radius.Pill)
                        streamInfo.detailChips.forEach { chip ->
                            val isPremiumChip = chip.startsWith("4K") || chip == "HDR10" || chip == "HLG" || chip == "杜比视界" || chip == "杜比全景声"
                            Box(
                                Modifier.clip(chipShape)
                                    .background(if (isPremiumChip) premiumBg else pillBg)
                                    .padding(horizontal = 8.dp, vertical = 3.dp),
                            ) {
                                AppText(
                                    chip,
                                    style = Theme.Type.NumericMicro,
                                    color = if (isPremiumChip) premiumText else pillText,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    if (streamInfo.autoRecoveredToSoftware) {
                        AppText(
                            "检测到硬件解码异常，已自动平滑切换至软件解码继续播放。",
                            style = Theme.Type.Micro,
                            color = if (onMedia) VideoOverlayTokens.IntroMarker else Theme.Colors.Accent,
                        )
                    }
                }
            }
        }
        if (onSelectSleepTimer != null) {
            Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                AppText(
                    if (!sleepTimerLabel.isNullOrBlank()) "定时关闭 · $sleepTimerLabel" else "定时关闭",
                    style = Theme.Type.Caption,
                    color = if (!sleepTimerLabel.isNullOrBlank()) Theme.Colors.Accent else secondaryText,
                )
                val timerChoices = listOf(null to "关闭", 0 to "播完本集", 15 to "15分", 30 to "30分", 60 to "60分")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                    verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                ) {
                    timerChoices.forEach { (minutes, label) ->
                        PlayerChip(
                            text = label,
                            onClick = { onSelectSleepTimer(minutes) },
                            selected = sleepTimerMinutes == minutes,
                            glass = !onMedia,
                        )
                    }
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
            AppText("片头片尾与书签", style = Theme.Type.Caption, color = secondaryText)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
            ) {
                PlayerChip(
                    text = introSummary,
                    onClick = onOpenIntroSettings,
                    glass = !onMedia,
                )
                PlayerChip(
                    text = if (bookmarkCount > 0) "精彩书签 ($bookmarkCount)" else "精彩书签",
                    onClick = onOpenBookmarks,
                    selected = bookmarkCount > 0,
                    glass = !onMedia,
                )
            }
        }
    }
}
