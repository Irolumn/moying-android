package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 计算横向选集速览自动定位到当前播放集时的起始索引（优先把当前集放在第 2 格位置，首尾安全夹紧）。 */
internal fun resolveEpisodeAutoScrollIndex(
    episodes: List<Episode>,
    currentEpisodeNumber: Int,
    leadingContext: Int = 1,
): Int {
    if (episodes.isEmpty()) return 0
    val idx = episodes.indexOfFirst { it.number == currentEpisodeNumber }
    if (idx < 0) return 0
    return (idx - leadingContext).coerceIn(0, (episodes.size - 1).coerceAtLeast(0))
}

/** 播放页竖屏下方 / 平板右侧的影片简介、演职员直搜、快捷操作条与选集/离线缓存详情区。 */
@Composable
internal fun PlayerDetailSection(
    movie: Movie,
    route: PlaybackRoute,
    nextBufferLabel: String?,
    episodes: List<Episode>,
    visibleEpisodes: List<Episode>,
    episodeRanges: List<List<Episode>>,
    selectedRangeIndex: Int,
    currentEpisodeNumber: Int,
    reverseEpisodes: Boolean,
    downloadMode: Boolean,
    cacheNotice: String?,
    isFavorite: Boolean,
    splitLayout: Boolean,
    bottomPadding: Dp,
    recordFor: (Episode) -> OfflineRecord?,
    progressFor: (Episode) -> EpisodeProgress?,
    onToggleFavorite: (() -> Unit)?,
    onManageCollections: (() -> Unit)? = null,
    onOpenRoutes: () -> Unit,
    onToggleReverseEpisodes: () -> Unit,
    onToggleDownloadMode: () -> Unit,
    onCacheAll: (List<Episode>) -> Unit,
    onSelectRange: (Int) -> Unit,
    onSelectEpisode: (Int) -> Unit,
    onToggleEpisodeDownload: (Episode) -> Unit,
    modifier: Modifier = Modifier,
    orderedEpisodes: List<Episode> = episodes,
    nextPreloadedEpisodeNumber: Int? = null,
    castActive: Boolean = false,
    onOpenCast: (() -> Unit)? = null,
    bookmarkCount: Int = 0,
    onOpenBookmarks: (() -> Unit)? = null,
    onSearchPerson: ((String) -> Unit)? = null,
    onOpenBrowser: (() -> Unit)? = null,
) {
    var episodesExpanded by rememberSaveable(movie.id, route.id) { mutableStateOf(false) }
    val directors = remember(movie.director) { parseCreditNames(movie.director, limit = 4) }
    val actors = remember(movie.cast) { parseCreditNames(movie.cast, limit = 12) }

    BoxWithConstraints(modifier) {
        val sideInset = if (splitLayout) Theme.Space.Medium else Theme.Space.Page
        val cardContentWidth = maxWidth - sideInset * 2 - Theme.Space.Large * 2
        val tileWidth = Theme.Layout.EpisodeChipWidth * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val episodeColumns = ((cardContentWidth + Theme.Space.Small) / (tileWidth + Theme.Space.Small))
            .toInt().coerceIn(1, Theme.Layout.EpisodeColumnsMax)
        val detailsScrollMotion = rememberScrollGlassMotion()
        LazyColumn(
            Modifier.fillMaxSize().nestedScroll(detailsScrollMotion.connection),
            contentPadding = PaddingValues(
                start = sideInset, top = Theme.Space.Small, end = sideInset,
                bottom = if (splitLayout) Theme.Space.Page else bottomPadding + Theme.Space.Page,
            ),
            verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
        ) {
            item(key = "player-meta-card") {
                ScrollGlassContainer(Modifier.fillMaxWidth(), motion = detailsScrollMotion) {
                    Column(
                        Modifier.fillMaxWidth().padding(Theme.Space.Large),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                    ) {
                        // 1. 独占整行的大标题与精炼元数据 + 可直点换源的当前线路徽标
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            WallpaperText(
                                text = movie.title,
                                style = Theme.Type.Title,
                                maxLines = 2,
                                modifier = Modifier.fillMaxWidth(),
                            )
                            val displayScore = PosterBadgePolicy.displayPosterScore(movie.score)
                                .takeIf { it.isNotBlank() }?.let { "★ $it" }
                            val displayStatus = PosterBadgePolicy.displayPosterStatus(movie.status)
                                .takeIf { it.isNotBlank() }
                            val metaLine = listOfNotNull(
                                displayScore,
                                movie.year.takeIf { it.isNotBlank() },
                                movie.region.takeIf { it.isNotBlank() },
                                movie.genres.takeIf { it.isNotBlank() },
                                displayStatus,
                            ).joinToString(" · ")
                            if (metaLine.isNotBlank()) {
                                WallpaperText(
                                    metaLine,
                                    style = Theme.Type.Caption,
                                    color = Theme.Colors.Secondary,
                                    maxLines = 2,
                                )
                            }
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                            ) {
                                Row(
                                    Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                                ) {
                                    val routeChipShape = RoundedCornerShape(Theme.Radius.Pill)
                                    Row(
                                        Modifier.heightIn(min = 30.dp)
                                            .clip(routeChipShape)
                                            .background(Theme.Colors.Surface.copy(alpha = if (Theme.isDark) 0.34f else 0.56f))
                                            .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = 0.45f), routeChipShape)
                                            .then(if (movie.id.isDeviceMovieId()) Modifier else {
                                                Modifier.hapticClickable(onClick = onOpenRoutes).semantics {
                                                    role = Role.Button
                                                    contentDescription = "当前线路 ${route.name}，点按切换线路或换源"
                                                }
                                            })
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        AppText(
                                            text = route.name.ifBlank { "默认线路" },
                                            style = Theme.Type.Micro,
                                            color = Theme.Colors.Text,
                                            maxLines = 1,
                                        )
                                        if (!movie.id.isDeviceMovieId()) {
                                            AppIcon(Theme.IconPaths.Chevron, Modifier.size(11.dp), tint = Theme.Colors.Muted)
                                        }
                                    }
                                    val meaningfulBuffer = nextBufferLabel?.takeIf {
                                        it.startsWith("下一集已缓冲") || it.startsWith("下一集已缓存")
                                    }
                                    if (meaningfulBuffer != null) {
                                        Row(
                                            Modifier.weight(1f, fill = false),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Box(
                                                Modifier.size(6.dp)
                                                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                                                    .background(Theme.Colors.Success),
                                            )
                                            AppText(
                                                meaningfulBuffer,
                                                style = Theme.Type.Micro,
                                                color = Theme.Colors.Success,
                                                maxLines = 1,
                                            )
                                        }
                                    }
                                }
                                if (onOpenBrowser != null) {
                                    val doubanChipShape = RoundedCornerShape(Theme.Radius.Pill)
                                    Row(
                                        Modifier.heightIn(min = 30.dp)
                                            .clip(doubanChipShape)
                                            .background(Theme.Colors.Surface.copy(alpha = if (Theme.isDark) 0.34f else 0.56f))
                                            .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = 0.45f), doubanChipShape)
                                            .hapticClickable(onClick = onOpenBrowser)
                                            .semantics {
                                                role = Role.Button
                                                contentDescription = "左滑或点按打开豆瓣评分内置浏览器"
                                            }
                                            .padding(horizontal = 10.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        AppText(
                                            text = "豆瓣",
                                            style = Theme.Type.Micro,
                                            color = Theme.Colors.Accent,
                                            maxLines = 1,
                                        )
                                        AppIcon(Theme.IconPaths.Chevron, Modifier.size(11.dp), tint = Theme.Colors.Accent)
                                    }
                                }
                            }
                        }

                        // 2. 独立 5 键快捷操作条（上图标 + 下标签，充裕触控热区，不再挤压片名）
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            if (onToggleFavorite != null) {
                                DetailQuickActionTile(
                                    label = if (isFavorite) "已收藏" else "收藏",
                                    iconPath = Theme.IconPaths.Bookmark,
                                    active = isFavorite,
                                    filledIcon = isFavorite,
                                    onClick = onToggleFavorite,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (!movie.id.isDeviceMovieId()) {
                                DetailQuickActionTile(
                                    label = if (downloadMode) "缓存中" else "缓存",
                                    iconPath = Theme.IconPaths.Download,
                                    active = downloadMode,
                                    onClick = onToggleDownloadMode,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (onOpenCast != null) {
                                DetailQuickActionTile(
                                    label = if (castActive) "投屏中" else "投屏",
                                    iconPath = Theme.IconPaths.Cast,
                                    active = castActive,
                                    onClick = onOpenCast,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (onOpenBookmarks != null) {
                                DetailQuickActionTile(
                                    label = if (bookmarkCount > 0) "书签 $bookmarkCount" else "书签",
                                    iconPath = Theme.IconPaths.Camera,
                                    active = bookmarkCount > 0,
                                    onClick = onOpenBookmarks,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            if (onManageCollections != null) {
                                DetailQuickActionTile(
                                    label = "分组",
                                    iconPath = Theme.IconPaths.Library,
                                    active = false,
                                    onClick = onManageCollections,
                                    modifier = Modifier.weight(1f),
                                )
                            } else if (!movie.id.isDeviceMovieId()) {
                                DetailQuickActionTile(
                                    label = "换源",
                                    iconPath = Theme.IconPaths.Refresh,
                                    active = false,
                                    onClick = onOpenRoutes,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }

                        // 3. 纯净剧情简介（与演职员彻底分离，首屏即见核心剧情）
                        if (movie.synopsis.isNotBlank()) {
                            PlayerSynopsis(movie.id, movie.synopsis)
                        }

                        // 4. 可点击导演 / 主演胶囊条（点按直搜全源相关作品）
                        if (directors.isNotEmpty() || actors.isNotEmpty()) {
                            val creditScroll = rememberScrollState()
                            Row(
                                Modifier.fillMaxWidth()
                                    .horizontalScrollEdgeFade(creditScroll)
                                    .horizontalScroll(creditScroll),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                directors.forEach { name ->
                                    PlayerCreditChip(
                                        name = name,
                                        roleBadge = "导",
                                        enabled = onSearchPerson != null,
                                        onClick = { onSearchPerson?.invoke(name) },
                                    )
                                }
                                actors.forEach { name ->
                                    PlayerCreditChip(
                                        name = name,
                                        roleBadge = null,
                                        enabled = onSearchPerson != null,
                                        onClick = { onSearchPerson?.invoke(name) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
            item(key = "player-episodes-card") {
                val cacheable = episodes.filter { it.url.isNotBlank() }
                val allCached = cacheable.isNotEmpty() && cacheable.all { recordFor(it)?.status == OfflineStatus.COMPLETED }
                val canCollapseStrip = episodes.size > 6 && !downloadMode
                val showCompactStrip = canCollapseStrip && !episodesExpanded
                ScrollGlassContainer(Modifier.fillMaxWidth(), motion = detailsScrollMotion) {
                    Column(
                        Modifier.fillMaxWidth().padding(Theme.Space.Large),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                            WallpaperText("选集", style = Theme.Type.Section)
                            WallpaperText(
                                "${episodes.size} 集",
                                style = Theme.Type.Caption,
                                color = Theme.Colors.Muted,
                                modifier = Modifier.weight(Theme.Size.Weight).padding(start = Theme.Space.Small),
                            )
                            if (episodes.size > 1) {
                                PlayerChip(if (reverseEpisodes) "倒序" else "正序", onToggleReverseEpisodes, glass = true)
                            }
                            if (downloadMode) {
                                PlayerChip("完成", onToggleDownloadMode, selected = true, glass = true)
                                PlayerChip(if (allCached) "已全缓" else "整剧", { if (!allCached) onCacheAll(cacheable) }, allCached, glass = true)
                            } else if (canCollapseStrip) {
                                PlayerChip(
                                    if (episodesExpanded) "收起" else "全部",
                                    { episodesExpanded = !episodesExpanded },
                                    selected = episodesExpanded,
                                    glass = true,
                                )
                            } else if (!movie.id.isDeviceMovieId()) {
                                PlayerChip("缓存", onToggleDownloadMode, glass = true)
                            }
                        }
                        if (downloadMode) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                            ) {
                                AppText(
                                    "点按剧集加入缓存、暂停或重试，点「完成」返回选集。",
                                    style = Theme.Type.Micro,
                                    color = Theme.Colors.Accent,
                                    modifier = Modifier.weight(1f),
                                )
                                if (episodeRanges.isNotEmpty()) {
                                    val rangeCacheable = visibleEpisodes.filter { it.url.isNotBlank() }
                                    val rangeCached = rangeCacheable.isNotEmpty() && rangeCacheable.all { recordFor(it)?.status == OfflineStatus.COMPLETED }
                                    PlayerChip(
                                        if (rangeCached) "本段已缓" else "缓存本段",
                                        { if (!rangeCached) onCacheAll(rangeCacheable) },
                                        selected = rangeCached,
                                        glass = true,
                                    )
                                }
                            }
                        }
                        cacheNotice?.let { AppText(it, style = Theme.Type.Micro, color = Theme.Colors.Accent) }
                        if (showCompactStrip) {
                            // 默认采用自动居中至当前播放集的横向选集速览条，长篇剧集不再拉出 50 格竖向长墙。
                            val stripState = rememberLazyListState(
                                initialFirstVisibleItemIndex = resolveEpisodeAutoScrollIndex(orderedEpisodes, currentEpisodeNumber),
                            )
                            LaunchedEffect(currentEpisodeNumber, orderedEpisodes.size, reverseEpisodes, route.id) {
                                val targetIndex = resolveEpisodeAutoScrollIndex(orderedEpisodes, currentEpisodeNumber)
                                stripState.animateScrollToItem(targetIndex)
                            }
                            LazyRow(
                                state = stripState,
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                            ) {
                                items(orderedEpisodes, key = { it.number }) { track ->
                                    EpisodeCacheTile(
                                        label = track.name,
                                        selected = track.number == currentEpisodeNumber,
                                        available = track.url.isNotBlank(),
                                        record = recordFor(track),
                                        progress = progressFor(track),
                                        preloaded = track.number == nextPreloadedEpisodeNumber,
                                        downloadMode = false,
                                        onPlay = { onSelectEpisode(track.number) },
                                        onDownloadAction = { onToggleEpisodeDownload(track) },
                                        modifier = Modifier.width(108.dp).height(56.dp),
                                    )
                                }
                                item(key = "expand-all-episodes") {
                                    val moreShape = RoundedCornerShape(16.dp)
                                    Row(
                                        Modifier.width(96.dp).height(56.dp)
                                            .clip(moreShape)
                                            .background(Theme.Colors.Surface.copy(alpha = if (Theme.isDark) 0.28f else 0.44f))
                                            .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = 0.48f), moreShape)
                                            .hapticClickable { episodesExpanded = true }
                                            .padding(horizontal = Theme.Space.Small),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
                                    ) {
                                        AppText("全部 ${episodes.size}", style = Theme.Type.Caption, color = Theme.Colors.Accent, maxLines = 1)
                                        AppIcon(Theme.IconPaths.Chevron, Modifier.size(13.dp), tint = Theme.Colors.Accent)
                                    }
                                }
                            }
                        } else {
                            if (episodeRanges.isNotEmpty()) {
                                EpisodeRangeTabs(
                                    ranges = episodeRanges,
                                    selectedIndex = selectedRangeIndex,
                                    onSelect = onSelectRange,
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                visibleEpisodes.chunked(episodeColumns).forEach { row ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                                        row.forEach { track ->
                                            EpisodeCacheTile(
                                                label = track.name,
                                                selected = track.number == currentEpisodeNumber,
                                                available = track.url.isNotBlank(),
                                                record = recordFor(track),
                                                progress = progressFor(track),
                                                preloaded = track.number == nextPreloadedEpisodeNumber,
                                                downloadMode = downloadMode,
                                                onPlay = { onSelectEpisode(track.number) },
                                                onDownloadAction = { onToggleEpisodeDownload(track) },
                                                modifier = Modifier.weight(Theme.Size.Weight).heightIn(min = 52.dp),
                                            )
                                        }
                                        repeat(episodeColumns - row.size) { Spacer(Modifier.weight(Theme.Size.Weight)) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            val cleanCredit = SourceCreditFormatter.formatForDisplay(movie.sourceCredit)
            if (cleanCredit.isNotBlank()) item(key = "player-source-credit") {
                PlayerDetailCaption(cleanCredit, Modifier.padding(horizontal = Theme.Space.Small))
            }
        }
    }
}

@Composable
private fun DetailQuickActionTile(
    label: String,
    iconPath: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    filledIcon: Boolean = false,
) {
    val shape = RoundedCornerShape(16.dp)
    val accent = Theme.Colors.Accent
    val bg = when {
        active -> Theme.Colors.AccentSurface.copy(alpha = if (Theme.isDark) 0.65f else 0.82f)
        Theme.isDark -> Theme.Colors.Surface.copy(alpha = 0.28f)
        else -> Color.White.copy(alpha = 0.46f)
    }
    val border = if (active) accent.copy(alpha = 0.56f) else Theme.Glass.RimLight
    Column(
        modifier
            .heightIn(min = 52.dp)
            .clip(shape)
            .background(bg)
            .border(Theme.Space.Hairline, border, shape)
            .dampedJellyClickable(tier = JellyPressTier.LIGHT, cancelOnDrag = true, shape = shape, onClick = onClick)
            .semantics {
                role = Role.Button
                contentDescription = label
            }
            .padding(horizontal = 4.dp, vertical = 7.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
    ) {
        AppIcon(
            pathData = iconPath,
            modifier = Modifier.size(18.dp),
            tint = if (active) accent else Theme.Colors.Text,
            filled = filledIcon,
        )
        AppText(
            text = label,
            style = Theme.Type.Micro,
            color = if (active) accent else Theme.Colors.Secondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun PlayerCreditChip(
    name: String,
    roleBadge: String?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(Theme.Radius.Pill)
    Row(
        Modifier.heightIn(min = 32.dp)
            .clip(shape)
            .background(Theme.Colors.Surface.copy(alpha = if (Theme.isDark) 0.30f else 0.52f))
            .border(Theme.Space.Hairline, Theme.Colors.Border.copy(alpha = 0.42f), shape)
            .then(if (enabled) Modifier.hapticClickable(onClick = onClick) else Modifier)
            .semantics {
                if (enabled) role = Role.Button
                contentDescription = if (roleBadge != null) "搜索导演 $name" else "搜索演员 $name"
            }
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (roleBadge != null) {
            Box(
                Modifier.clip(RoundedCornerShape(Theme.Radius.Tag))
                    .background(Theme.Colors.Accent.copy(alpha = 0.18f))
                    .padding(horizontal = 4.dp, vertical = 1.dp),
            ) {
                AppText(roleBadge, style = Theme.Type.Micro, color = Theme.Colors.Accent, maxLines = 1)
            }
        }
        AppText(name, style = Theme.Type.Caption, color = Theme.Colors.Text, maxLines = 1)
    }
}
