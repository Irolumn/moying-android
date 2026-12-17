package com.moying.app

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** 播放页竖屏下方 / 平板右侧的影片简介、选集与离线缓存详情区。 */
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
) {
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
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                            WallpaperText(movie.title, style = Theme.Type.PageTitle, modifier = Modifier.weight(Theme.Size.Weight))
                            if (onToggleFavorite != null) FavoriteButton(isFavorite, onToggleFavorite)
                            if (onManageCollections != null) PlayerChip("分组", onManageCollections, glass = true)
                            PlayerChip("换源", onOpenRoutes, glass = true)
                        }
                        val displayScore = PosterBadgePolicy.displayPosterScore(movie.score)?.let { "★ $it" }
                        val displayStatus = PosterBadgePolicy.displayPosterStatus(movie.status)
                        val metaLine = listOfNotNull(
                            displayScore,
                            displayStatus,
                            movie.year.takeIf { it.isNotBlank() },
                            movie.region.takeIf { it.isNotBlank() },
                            movie.genres.takeIf { it.isNotBlank() },
                        ).joinToString(" · ")
                        if (metaLine.isNotBlank()) {
                            WallpaperText(metaLine, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                        }
                        val cleanBuffer = nextBufferLabel?.takeUnless { it == "下一集等待预缓冲" }
                        val routeLine = listOfNotNull(route.name.takeIf { it.isNotBlank() }, cleanBuffer).joinToString(" · ")
                        if (routeLine.isNotBlank()) {
                            WallpaperText(routeLine, style = Theme.Type.Caption, color = Theme.Colors.Muted)
                        }
                        PlayerSynopsis(movie.id, remember(movie) {
                            listOfNotNull(
                                movie.director.takeIf { it.isNotBlank() }?.let { "导演  $it" },
                                movie.cast.takeIf { it.isNotBlank() }?.let { "主演  $it" },
                                movie.synopsis,
                            ).joinToString("\n")
                        })
                    }
                }
            }
            item(key = "player-episodes-card") {
                val cacheable = episodes.filter { it.url.isNotBlank() }
                val allCached = cacheable.isNotEmpty() && cacheable.all { recordFor(it)?.status == OfflineStatus.COMPLETED }
                ScrollGlassContainer(Modifier.fillMaxWidth(), motion = detailsScrollMotion) {
                    Column(
                        Modifier.fillMaxWidth().padding(Theme.Space.Large),
                        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                            WallpaperText("选集", style = Theme.Type.Section)
                            WallpaperText("${episodes.size} 集", style = Theme.Type.Caption, color = Theme.Colors.Muted, modifier = Modifier.weight(Theme.Size.Weight).padding(start = Theme.Space.Small))
                            if (episodes.size > 1) {
                                PlayerChip(if (reverseEpisodes) "倒序" else "正序", onToggleReverseEpisodes, glass = true)
                            }
                            PlayerChip(
                                if (downloadMode) "完成" else "缓存",
                                onToggleDownloadMode,
                                selected = downloadMode,
                                glass = true,
                            )
                            if (downloadMode) {
                                PlayerChip(if (allCached) "已全缓" else "整剧", { if (!allCached) onCacheAll(cacheable) }, allCached, glass = true)
                            }
                        }
                        if (downloadMode) {
                            AppText("点击剧集即可加入离线缓存、暂停或重试，点「完成」回到选集模式。", style = Theme.Type.Micro, color = Theme.Colors.Accent)
                        }
                        cacheNotice?.let { AppText(it, style = Theme.Type.Micro, color = Theme.Colors.Accent) }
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
            val cleanCredit = SourceCreditFormatter.formatForDisplay(movie.sourceCredit)
            if (cleanCredit.isNotBlank()) item(key = "player-source-credit") {
                PlayerDetailCaption(cleanCredit, Modifier.padding(horizontal = Theme.Space.Small))
            }
        }
    }
}
