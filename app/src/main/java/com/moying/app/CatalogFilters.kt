package com.moying.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp

internal data class AppliedFilterChip(
    val facet: CatalogFacet,
    val label: String,
)

/** 提取当前生效的非子分类多维筛选条件，供独立可删胶囊条与徽章计数共用。 */
internal fun resolveAppliedFilterChips(
    facets: List<CatalogFacet>,
    activeFilters: Map<String, String>,
): List<AppliedFilterChip> = facets
    .asSequence()
    .filterNot { it.key == CatalogSubtype }
    .mapNotNull { facet ->
        val value = activeFilters[facet.key] ?: return@mapNotNull null
        if (value == facet.defaultValue) return@mapNotNull null
        val label = facet.options.firstOrNull { it.value == value }?.label ?: return@mapNotNull null
        AppliedFilterChip(facet, label)
    }
    .toList()

@Composable
internal fun CatalogBrowseHeader(state: HomeState, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable(state.sourceId) { mutableStateOf(false) }
    val facets = state.catalog.facets(state.category, state.filters)
    val subtype = facets.firstOrNull { it.key == CatalogSubtype }
    val refinements = facets.filterNot { it.key == CatalogSubtype }
    val appliedChips = remember(refinements, state.filters) {
        resolveAppliedFilterChips(refinements, state.filters)
    }
    val showFilters = expanded && refinements.isNotEmpty()
    val reducedMotion = LocalReducedMotion.current
    val expandSizeSpec = if (reducedMotion) snap<IntSize>() else AppleMotion.critical()

    Column(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
        ) {
            val tabsRadius by animateDpAsState(
                targetValue = if (Theme.stylePack.isSignature) Theme.Radius.Card else if (subtype == null) 26.dp else 22.dp,
                animationSpec = if (reducedMotion) snap() else spring(Spring.DampingRatioNoBouncy, 440f),
                label = "catalog-tabs-radius",
            )
            val tabsShape = RoundedCornerShape(tabsRadius)
            // 始终以内容自适应包裹（受 weight(1f) 上界约束），少频道时紧致无空洞，多频道时顺滑横滚。
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                AmbientGlassSurface(
                    modifier = Modifier.heightIn(min = 52.dp),
                    shape = tabsShape,
                    lightResponse = false,
                    style = CatalogGlassStyle.SCROLL,
                ) {
                    Column {
                        key(state.sourceId) {
                            CategoryTabs(
                                categories = state.catalog.channels,
                                selected = state.category,
                                onSelect = state::selectCategory,
                                compactWrap = true,
                            )
                        }
                        key(state.sourceId, state.category) {
                            subtype?.let { facet ->
                                val dividerColor = Theme.Colors.Border.copy(alpha = if (Theme.isDark) 0.30f else 0.44f)
                                val tabs = remember(facet) { facet.displayOptions().map { CatalogChannel(it.value, it.label) } }
                                CategoryTabs(
                                    categories = tabs,
                                    selected = state.filters[facet.key] ?: facet.defaultValue,
                                    onSelect = { state.setFilter(facet.key, it) },
                                    modifier = Modifier.drawBehind {
                                        val inset = Theme.Space.Medium.toPx().coerceAtMost(size.width * 0.2f)
                                        drawLine(
                                            color = dividerColor,
                                            start = Offset(inset, 0f),
                                            end = Offset((size.width - inset).coerceAtLeast(inset), 0f),
                                            strokeWidth = Theme.Space.Hairline.toPx(),
                                        )
                                    },
                                    textStyle = Theme.Type.Label,
                                    compactWrap = true,
                                )
                            }
                        }
                    }
                }
            }
            if (refinements.isNotEmpty()) {
                val active = showFilters || appliedChips.isNotEmpty()
                val filterTint by animateColorAsState(
                    targetValue = if (active) Theme.Colors.AccentSurface else Theme.Glass.Fill,
                    animationSpec = AppleMotion.colorSmooth(reducedMotion),
                    label = "filter-pill-tint",
                )
                val filterContentColor by animateColorAsState(
                    targetValue = if (active) Theme.Colors.Accent else Theme.Colors.Secondary,
                    animationSpec = AppleMotion.colorSmooth(reducedMotion),
                    label = "filter-pill-content",
                )
                val chevronRotation by animateFloatAsState(
                    targetValue = if (showFilters) 180f else 0f,
                    animationSpec = AppleMotion.floatSnappy(reducedMotion),
                    label = "filter-chevron-rotation",
                )
                AmbientGlassSurface(
                    shape = RoundedCornerShape(Theme.Radius.Pill),
                    tint = filterTint,
                    style = CatalogGlassStyle.SCROLL,
                    pressDeformation = true,
                    pressTier = JellyPressTier.LIGHT,
                ) {
                    Row(
                        Modifier.heightIn(min = 52.dp)
                            .hapticClickable { expanded = !expanded }
                            .semantics { stateDescription = if (showFilters) "已展开" else "已收起" }
                            .padding(horizontal = Theme.Space.Medium),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                    ) {
                        AppText("筛选", style = Theme.Type.Label, color = filterContentColor)
                        if (appliedChips.isNotEmpty()) {
                            Box(
                                Modifier.heightIn(min = 18.dp).widthIn(min = 18.dp)
                                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                                    .background(Theme.Colors.Accent)
                                    .padding(horizontal = 5.dp, vertical = 1.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                AppText(
                                    appliedChips.size.toString(),
                                    style = Theme.Type.NumericMicro,
                                    color = Theme.Colors.OnAccent,
                                )
                            }
                        }
                        AppIcon(
                            Theme.IconPaths.ChevronDown,
                            Modifier.size(14.dp).rotate(chevronRotation),
                            tint = filterContentColor,
                        )
                    }
                }
            }
        }

        key(state.sourceId, state.category) {
            AnimatedVisibility(
                visible = showFilters,
                enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) + expandVertically(expandSizeSpec),
                exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) + shrinkVertically(expandSizeSpec),
            ) {
                AmbientGlassSurface(
                    Modifier.fillMaxWidth().padding(top = Theme.Space.Small),
                    shape = RoundedCornerShape(24.dp),
                    lightResponse = false,
                    style = CatalogGlassStyle.SCROLL,
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(Theme.Space.Medium),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                    ) {
                        for (facet in refinements) key(facet.key) {
                            CatalogFacetRow(facet, state.filters[facet.key], state::setFilter)
                        }
                        Row(
                            Modifier.fillMaxWidth().padding(top = Theme.Space.XSmall),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            AppText(
                                if (appliedChips.isNotEmpty()) "已选 ${appliedChips.size} 项条件" else "轻点条件即时筛选",
                                style = Theme.Type.Micro,
                                color = Theme.Colors.Muted,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                            ) {
                                if (appliedChips.isNotEmpty() || state.filters.isNotEmpty()) {
                                    CatalogTextAction(
                                        if (appliedChips.isNotEmpty()) "重置 (${appliedChips.size})" else "重置筛选",
                                        state::resetFilters,
                                    )
                                }
                                CatalogTextAction("收起", { expanded = false })
                            }
                        }
                    }
                }
            }
            AnimatedVisibility(
                visible = !showFilters && appliedChips.isNotEmpty(),
                enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) + expandVertically(expandSizeSpec),
                exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) + shrinkVertically(expandSizeSpec),
            ) {
                val chipsScroll = rememberScrollState()
                Row(
                    Modifier.fillMaxWidth().padding(top = Theme.Space.Small),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                ) {
                    Row(
                        Modifier.weight(1f)
                            .horizontalScrollEdgeFade(chipsScroll, fadeWidth = 16.dp)
                            .horizontalScroll(chipsScroll),
                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        appliedChips.forEach { chip ->
                            val chipShape = RoundedCornerShape(Theme.Radius.Pill)
                            Row(
                                Modifier.heightIn(min = 36.dp)
                                    .clip(chipShape)
                                    .background(Theme.Colors.AccentSurface.copy(alpha = if (Theme.isDark) 0.72f else 0.88f))
                                    .border(Theme.Space.Hairline, Theme.Colors.Accent.copy(alpha = 0.34f), chipShape)
                                    .hapticClickable { state.setFilter(chip.facet.key, chip.facet.defaultValue) }
                                    .semantics {
                                        role = Role.Button
                                        contentDescription = "移除筛选：${chip.facet.label} ${chip.label}"
                                    }
                                    .padding(start = Theme.Space.Medium, end = Theme.Space.Small, top = Theme.Space.XSmall, bottom = Theme.Space.XSmall),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                AppText(chip.label, style = Theme.Type.Caption, color = Theme.Colors.Accent, maxLines = 1)
                                Box(
                                    Modifier.size(16.dp)
                                        .clip(chipShape)
                                        .background(Theme.Colors.Accent.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    AppIcon(Theme.IconPaths.Close, Modifier.size(10.dp), tint = Theme.Colors.Accent)
                                }
                            }
                        }
                    }
                    CatalogTextAction("重置", state::resetFilters)
                }
            }
        }

        when {
            state.catalogLoading -> WallpaperText(
                "正在读取片源分类…",
                Modifier.padding(top = Theme.Space.Small),
                style = Theme.Type.Caption,
                color = Theme.Colors.Muted,
            )
            state.catalogError != null -> Row(
                Modifier.fillMaxWidth().padding(top = Theme.Space.XSmall),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
            ) {
                WallpaperText(
                    state.catalogError.orEmpty(),
                    Modifier.weight(1f),
                    style = Theme.Type.Caption,
                    color = Theme.Colors.Secondary,
                    maxLines = 2,
                )
                CatalogTextAction("重试分类", state::retryCatalog)
            }
        }
    }
}

@Composable
private fun CatalogFacetRow(
    facet: CatalogFacet,
    filterValue: String?,
    onSelect: (String, String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedValue = filterValue ?: facet.defaultValue
    val items = remember(facet) {
        facet.displayOptions().map { SlidingPillItem(it.value, it.label) }
    }
    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
    ) {
        AppText(
            facet.label,
            Modifier.widthIn(min = 42.dp, max = 76.dp),
            style = Theme.Type.Caption,
            color = Theme.Colors.Secondary,
            maxLines = 2,
        )
        SlidingGlassPillRow(
            items = items,
            selectedId = selectedValue,
            onSelect = { optionValue -> onSelect(facet.key, optionValue) },
            modifier = Modifier.weight(1f),
            textStyle = Theme.Type.Label,
            compactWrap = false,
            itemRole = Role.RadioButton,
            minItemHeight = 38.dp,
            itemHorizontalPadding = Theme.Space.Small,
            itemSpacing = Theme.Space.XSmall,
            containerHorizontalPadding = 2.dp,
            containerVerticalPadding = 2.dp,
            pillVerticalInset = 1.dp,
        )
    }
}

private fun CatalogFacet.displayOptions(): List<CatalogOption> =
    if (defaultValue.isEmpty() && options.none { it.value.isEmpty() }) {
        listOf(CatalogOption("", if (label == "排序") "默认" else "全部")) + options
    } else options

@Composable
private fun CatalogTextAction(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.heightIn(min = Theme.Size.Touch).clip(RoundedCornerShape(Theme.Radius.Pill))
            .hapticClickable(onClick = onClick).padding(horizontal = Theme.Space.Small),
        contentAlignment = Alignment.Center,
    ) {
        AppText(label, style = Theme.Type.Label, color = Theme.Colors.Accent, maxLines = 1)
    }
}

@Composable
internal fun CatalogEmptyState(
    state: HomeState,
    localOnly: Boolean,
    onOpenSources: () -> Unit,
    onSearchOtherSources: (() -> Unit)?,
) {
    val recovery = discoveryRecovery(
        failed = state.loadError != null,
        query = state.query,
        filtered = state.filters.isNotEmpty(),
        localOnly = localOnly,
        canSearchOtherSources = onSearchOtherSources != null,
    )
    fun perform(action: DiscoveryAction) {
        when (action) {
            DiscoveryAction.RETRY -> state.retryLoad()
            DiscoveryAction.REFRESH -> state.refresh()
            DiscoveryAction.SOURCES, DiscoveryAction.ADD -> onOpenSources()
            DiscoveryAction.RESET_FILTERS -> state.resetFilters()
            DiscoveryAction.SEARCH_ALL -> onSearchOtherSources?.invoke()
            DiscoveryAction.CLEAR_QUERY -> state.setQuery("")
        }
    }
    ScrollGlassContainer(Modifier.widthIn(max = 540.dp).fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().background(Theme.Colors.Surface.copy(alpha = .68f)).padding(Theme.Space.Page),
            verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
        ) {
            Box(Modifier.size(76.dp, 50.dp).clip(RoundedCornerShape(14.dp))) {
                CinemaStandIn(state.sourceId)
            }
            WallpaperText(recovery.title, style = Theme.Type.Title, color = Theme.Colors.Text)
            WallpaperText(recovery.message, style = Theme.Type.Body, color = Theme.Colors.Secondary, maxLines = 4)
            BoxWithConstraints(Modifier.fillMaxWidth().padding(top = Theme.Space.Small)) {
                val second = recovery.secondary
                val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
                if (second == null || maxWidth < (200 + 88 * scale).dp) {
                    Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        val width = Modifier.widthIn(max = (112 + 88 * scale).dp)
                        ActionButton(recovery.primary.label, { perform(recovery.primary) }, width)
                        if (second != null) ActionButton(second.label, { perform(second) }, width, primary = false)
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        ActionButton(recovery.primary.label, { perform(recovery.primary) }, Modifier.weight(1f))
                        ActionButton(second.label, { perform(second) }, Modifier.weight(1f), primary = false)
                    }
                }
            }
        }
    }
}

@Composable
internal fun CrossSourceResult(
    group: HomeState.SearchGroup,
    sourceChecks: Map<String, SourceCheckResult> = emptyMap(),
    onLongClick: ((Movie) -> Unit)? = null,
    onOpen: (Movie) -> Unit,
) {
    val (source, movie) = group.first
    val count = group.matches.size
    var expanded by rememberSaveable(movie.id) { mutableStateOf(false) }
    val reducedMotion = LocalReducedMotion.current
    val expandSpec = if (reducedMotion) snap<IntSize>() else AppleMotion.critical()
    val statusSnippet = PosterBadgePolicy.displayPosterStatus(movie.status)
    val scoreSnippet = PosterBadgePolicy.displayPosterScore(movie.score).takeIf { it.isNotBlank() }
    val detail = when {
        count == 1 -> listOf(source.name, statusSnippet).filter { it.isNotBlank() }.joinToString(" · ")
        expanded -> "点击收起 $count 个片源对比"
        else -> listOf(statusSnippet, "点击展开对比片源").filter { it.isNotBlank() }.joinToString(" · ")
    }
    Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
        SearchCandidateRow(
            title = movie.title,
            sourceName = listOf(movie.year, detail).filter { it.isNotBlank() }.joinToString(" · "),
            poster = movie.poster,
            scoreBadge = scoreSnippet,
            badge = if (count > 1) "${count} 源可播" else null,
            trailingChevron = count > 1,
            chevronExpanded = expanded,
            onLongClick = onLongClick?.let { handler -> { handler(movie) } },
        ) {
            if (count == 1) onOpen(movie) else expanded = !expanded
        }
        AnimatedVisibility(
            visible = expanded && count > 1,
            enter = fadeIn(AppleMotion.floatSmooth(reducedMotion)) + expandVertically(expandSpec),
            exit = fadeOut(AppleMotion.floatSnappy(reducedMotion)) + shrinkVertically(expandSpec),
        ) {
            val containerShape = RoundedCornerShape(18.dp)
            AmbientGlassSurface(
                Modifier.fillMaxWidth()
                    .padding(start = Theme.Space.Medium)
                    .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = if (Theme.isDark) 0.42f else 0.56f), containerShape),
                shape = containerShape,
                lightResponse = false,
                style = CatalogGlassStyle.SCROLL,
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Small, vertical = Theme.Space.XSmall),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    group.matches.forEachIndexed { idx, match ->
                        if (idx > 0) {
                            Box(
                                Modifier.fillMaxWidth()
                                    .padding(horizontal = Theme.Space.Small)
                                    .heightIn(min = Theme.Space.Hairline)
                                    .background(Theme.Colors.Border.copy(alpha = if (Theme.isDark) 0.24f else 0.36f)),
                            )
                        }
                        val check = sourceChecks[match.source.id]?.takeIf { it.status == SourceAvailability.AVAILABLE && it.latencyMillis > 0L }
                        val matchStatus = PosterBadgePolicy.displayPosterStatus(match.movie.status).ifBlank { "立即播放" }
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = Theme.Size.Touch)
                                .clip(RoundedCornerShape(12.dp))
                                .hapticClickable { onOpen(match.movie) }
                                .padding(horizontal = Theme.Space.Small),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            AppText(match.source.name, Modifier.weight(1f), style = Theme.Type.Label, maxLines = 1)
                            if (check != null) {
                                val latencyColor = if (check.latencyMillis <= 600L) Theme.Colors.Success else Theme.Colors.Warning
                                Box(
                                    Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                                        .background(latencyColor.copy(alpha = 0.14f))
                                        .padding(horizontal = 6.dp, vertical = 1.dp),
                                ) {
                                    AppText("${check.latencyMillis}ms", style = Theme.Type.NumericMicro, color = latencyColor)
                                }
                            }
                            AppText(
                                matchStatus,
                                style = Theme.Type.Caption,
                                color = Theme.Colors.Accent,
                                maxLines = 1,
                                modifier = Modifier.widthIn(max = 112.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun CrossSourceSearchStatus(state: HomeState, onRetry: () -> Unit) {
    val resultCount = state.crossSourceGroups.size
    val failed = state.crossSourceFailed
    val progress = "${state.crossSourceCompleted}/${state.crossSourceTotal} 个片源"
    val reducedMotion = LocalReducedMotion.current
    val spinState: State<Float>? = if (state.crossSourceRunning && !reducedMotion) {
        rememberInfiniteTransition(label = "cross-source-spin").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 880, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "cross-source-angle",
        )
    } else null
    val message = when {
        state.crossSourceRunning -> "正在并发搜索片源 · $progress"
        state.crossSourceStopped -> "已停止搜索 · $progress"
        failed == state.crossSourceTotal && resultCount == 0 -> "其他片源暂时无法搜索"
        resultCount == 0 && failed == 0 -> "暂未找到相关影片"
        resultCount == 0 -> "已完成的片源未找到相关影片"
        else -> "聚合找到 $resultCount 部影片"
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
        ) {
            if (state.crossSourceRunning) {
                AppIcon(
                    Theme.IconPaths.Refresh,
                    Modifier.size(15.dp).graphicsLayer { rotationZ = spinState?.value ?: 0f },
                    tint = Theme.Colors.Accent,
                )
            }
            Column(Modifier.weight(1f)) {
                WallpaperText(message, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                if (failed > 0) {
                    WallpaperText("$failed 个片源响应超时或失败", style = Theme.Type.Micro, color = Theme.Colors.Muted)
                }
            }
            when {
                state.crossSourceRunning -> CatalogTextAction("停止搜索", state::cancelCrossSourceSearch)
                state.crossSourceStopped || failed > 0 || resultCount == 0 -> CatalogTextAction("重新搜索", onRetry)
            }
        }
        if (state.crossSourceRunning && state.crossSourceTotal > 0) {
            val fraction = (state.crossSourceCompleted.toFloat() / state.crossSourceTotal.toFloat()).coerceIn(0.08f, 1f)
            ThinProgressFraction(fraction)
        }
    }
}
