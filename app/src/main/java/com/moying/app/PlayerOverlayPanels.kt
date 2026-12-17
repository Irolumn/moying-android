package com.moying.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.unit.Dp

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
    canToggleEpisodeOrder: Boolean,
    reverseEpisodes: Boolean,
    reducedMotion: Boolean,
    dismissInteractionSource: MutableInteractionSource,
    onToggleReverseEpisodes: () -> Unit,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.(compactPanel: Boolean) -> Unit,
) {
    val panelControlsClearance = if (fullscreen) {
        Theme.Size.PlayerControlsHeight + Theme.Space.Small + Theme.Space.Small + Theme.Space.Small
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
        enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) +
            scaleIn(initialScale = 0.94f, transformOrigin = TransformOrigin(1f, 1f), animationSpec = AppleMotion.floatSmooth(reducedMotion)) +
            slideInVertically(AppleMotion.offsetSmooth(reducedMotion)) { 16 },
        exit = fadeOut(AppleMotion.floatSmooth(reducedMotion)) +
            scaleOut(targetScale = 0.95f, transformOrigin = TransformOrigin(1f, 1f), animationSpec = AppleMotion.floatSmooth(reducedMotion)),
    ) {
        val topClearance = if (fullscreen) cutoutTop + Theme.Size.PlayerStatusHeight + Theme.Space.Small
            else Theme.Space.Small
        val panelHeight = minOf(panelMaxHeight, (stageMaxHeight - panelControlsClearance - topClearance).coerceAtLeast(Theme.Space.None))
        val compactPanel = panelHeight < Theme.Size.PlayerPanelHeaderHeight + Theme.Size.Touch + Theme.Space.Small + Theme.Space.Small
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
    currentEpisodeNumber: Int,
    panelColumns: Int,
    compactPanel: Boolean,
    recordFor: (Episode) -> OfflineRecord?,
    progressFor: (Episode) -> EpisodeProgress?,
    onSelectRange: (Int) -> Unit,
    onSelectEpisode: (Int) -> Unit,
    onToggleEpisodeDownload: (Episode) -> Unit,
) {
    switchNotice?.let {
        AppText(it, style = Theme.Type.Micro, color = Theme.Colors.Accent, modifier = Modifier.padding(bottom = Theme.Space.XSmall))
    }
    if (episodeRanges.isNotEmpty()) {
        EpisodeRangeTabs(
            ranges = episodeRanges,
            selectedIndex = selectedRangeIndex,
            onSelect = onSelectRange,
            modifier = Modifier.padding(bottom = Theme.Space.Small),
        )
    }
    val visibleCurrentIndex = visibleEpisodes.indexOfFirst { it.number == currentEpisodeNumber }.coerceAtLeast(0)
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = visibleCurrentIndex)
    LazyVerticalGrid(
        columns = GridCells.Fixed(panelColumns),
        modifier = Modifier.weight(Theme.Size.Weight),
        state = gridState,
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        items(visibleEpisodes, key = { it.number }) { track ->
            EpisodeCacheTile(
                label = track.name,
                selected = track.number == currentEpisodeNumber,
                available = track.url.isNotBlank(),
                record = recordFor(track),
                progress = progressFor(track),
                downloadMode = false,
                onPlay = { onSelectEpisode(track.number) },
                onDownloadAction = { onToggleEpisodeDownload(track) },
                modifier = if (compactPanel) Modifier.heightIn(min = Theme.Size.PlayerPanelHeaderHeight)
                else Modifier.heightIn(min = Theme.Size.Touch),
            )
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
    val otherSources = remember(currentEpisode, alternatives, repository) {
        alternatives.map { target ->
            target to (currentEpisode?.let {
                matchRouteEpisode(it, repository.getPlaybackRoutes(target.id))
            } != null)
        }.sortedByDescending { it.second }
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
            items(otherSources, key = { it.first.id }) { (target, matched) ->
                val cleanCredit = SourceCreditFormatter.formatForDisplay(target.sourceCredit)
                val name = cleanCredit.substringAfter("片源：").substringBefore('·').trim().ifBlank { target.title }
                val hasPlayable = repository.getPlaybackRoutes(target.id).any { r -> r.episodes.any { it.url.isNotBlank() } }
                PlayerChip(
                    if (matched) name else "$name · 需选集",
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
