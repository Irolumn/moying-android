package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 离线剧集分组默认是否展开：集数 <= 3 集或含正在下载/等待/失败任务时展开，大部头已完成剧集默认折叠保流畅。 */
internal fun defaultOfflineGroupExpanded(records: List<OfflineRecord>): Boolean =
    records.size <= 3 || records.any {
        it.status == OfflineStatus.DOWNLOADING ||
            it.status == OfflineStatus.FAILED ||
            it.status == OfflineStatus.WAITING
    }

@Stable
internal class OfflineCachePanelState {
    var confirmClear by mutableStateOf(false)
    var confirmMovie by mutableStateOf<OfflineRecordGroup?>(null)
    var confirmRecord by mutableStateOf<OfflineRecord?>(null)
    val expandedOverrides = mutableStateMapOf<String, Boolean>()
    var tempUsage by mutableStateOf<AppCacheUsage?>(null)
    var clearingTemp by mutableStateOf(false)
    var tempNotice by mutableStateOf<String?>(null)

    fun isGroupExpanded(group: OfflineRecordGroup): Boolean =
        expandedOverrides[group.movie.id] ?: defaultOfflineGroupExpanded(group.records)

    fun toggleGroupExpanded(group: OfflineRecordGroup) {
        expandedOverrides[group.movie.id] = !isGroupExpanded(group)
    }
}

@Composable
internal fun rememberOfflineCachePanelState(cache: OfflineCacheManager): OfflineCachePanelState {
    val state = remember(cache) { OfflineCachePanelState() }
    val appContext = LocalContext.current.applicationContext
    LaunchedEffect(cache) { cache.refreshAvailableSpace() }
    LaunchedEffect(cache, cache.state.records.size) {
        state.tempUsage = withContext(Dispatchers.IO) { AppStorageCleaner.measure(appContext) }
    }
    return state
}

/** 渲染离线缓存所有破坏性操作的统一液态玻璃二次确认弹窗。 */
@Composable
internal fun OfflineCacheDialogs(
    cache: OfflineCacheManager,
    panelState: OfflineCachePanelState,
) {
    if (panelState.confirmClear) {
        GlassConfirmDialog(
            title = "清空离线缓存？",
            body = "将删除全部主动缓存和下载中的任务，释放 ${formatSize(cache.state.totalBytes)} 空间。观看历史与收藏不受影响。",
            confirmLabel = "确认清空",
            onDismiss = { panelState.confirmClear = false },
            onConfirm = {
                cache.clearAll()
                panelState.confirmClear = false
            },
        )
    }
    panelState.confirmMovie?.let { group ->
        GlassConfirmDialog(
            title = "删除整剧缓存？",
            body = "将删除「${group.movie.title}」的全部 ${group.records.size} 集缓存与任务，释放 ${formatSize(group.bytes)} 空间。",
            confirmLabel = "确认删除",
            onDismiss = { panelState.confirmMovie = null },
            onConfirm = {
                cache.deleteMovie(group.movie.id)
                panelState.confirmMovie = null
            },
        )
    }
    panelState.confirmRecord?.let { target ->
        val epTitle = target.episodeName.ifBlank { "第${target.episode}集" }
        GlassConfirmDialog(
            title = "删除单集缓存？",
            body = "将移除「${target.movie.title} · $epTitle」并释放 ${formatSize(target.bytes)} 本地空间。",
            confirmLabel = "确认删除",
            onDismiss = { panelState.confirmRecord = null },
            onConfirm = {
                cache.cancel(target.cacheKey)
                panelState.confirmRecord = null
            },
        )
    }
}

/**
 * 真正可复用的 LazyVerticalGrid 离线缓存项：
 * 顶部概览卡独立占满行，下方每部已缓存剧集作为独立虚拟化网格项参与按需复用与折叠展开。
 */
internal fun LazyGridScope.offlineCacheItems(
    cache: OfflineCacheManager,
    panelState: OfflineCachePanelState,
    motion: ScrollGlassMotion?,
    downloadConcurrencyLabel: String,
    cacheLimitMb: Int,
    onOpenEpisode: (movieId: String, routeId: String, episode: Int) -> Unit,
) {
    val state = cache.state
    val groups = groupedRecords(state.records)
    val nextKey = state.records.firstOrNull { it.pending }?.cacheKey

    item(key = "offline-summary", contentType = "offline-summary", span = { GridItemSpan(maxLineSpan) }) {
        OfflineStorageOverviewCard(
            cache = cache,
            state = state,
            panelState = panelState,
            motion = motion,
            downloadConcurrencyLabel = downloadConcurrencyLabel,
            cacheLimitMb = cacheLimitMb,
        )
    }

    if (groups.isEmpty()) {
        item(key = "offline-empty", contentType = "offline-empty", span = { GridItemSpan(maxLineSpan) }) {
            ScrollGlassContainer(Modifier.fillMaxWidth(), motion = motion) {
                Column(
                    Modifier.fillMaxWidth().heightIn(min = Theme.ScrollGlass.MinHeight)
                        .padding(horizontal = Theme.ScrollGlass.ContentPadding, vertical = Theme.Space.XXLarge),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium, Alignment.CenterVertically),
                ) {
                    AppIcon(Theme.IconPaths.Download, tint = Theme.Colors.Muted)
                    WallpaperText(
                        if (cache.indexUnavailable) "离线记录读取失败" else "暂无离线缓存",
                        style = Theme.Type.Label,
                        color = Theme.Colors.Secondary,
                    )
                    WallpaperText(
                        if (cache.indexUnavailable) "已保留本地文件并暂停下载，请重启墨映重试。"
                        else "可在播放页或详情页选集区点「缓存」选择剧集下载。",
                        style = Theme.Type.Caption,
                        color = Theme.Colors.Muted,
                    )
                }
            }
        }
    } else {
        items(
            items = groups,
            key = { "offline-group-${it.movie.id}" },
            contentType = { "offline-group" },
        ) { group ->
            OfflineGroupCard(
                group = group,
                nextKey = nextKey,
                expanded = panelState.isGroupExpanded(group),
                onToggleExpanded = { panelState.toggleGroupExpanded(group) },
                cache = cache,
                motion = motion,
                onDeleteMovie = { panelState.confirmMovie = group },
                onDeleteRecord = { panelState.confirmRecord = it },
                onOpenEpisode = onOpenEpisode,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun OfflineStorageOverviewCard(
    cache: OfflineCacheManager,
    state: OfflineCacheState,
    panelState: OfflineCachePanelState,
    motion: ScrollGlassMotion?,
    downloadConcurrencyLabel: String,
    cacheLimitMb: Int,
) {
    val appContext = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val activeDownload = state.records.firstOrNull { it.status == OfflineStatus.DOWNLOADING }
    val downloadingCount = state.records.count {
        it.status == OfflineStatus.DOWNLOADING || it.status == OfflineStatus.QUEUED || it.status == OfflineStatus.WAITING
    }
    val cacheLimitLabel = CacheLimitTuning.formatLimitLabel(cacheLimitMb)

    ScrollGlassContainer(Modifier.fillMaxWidth(), motion = motion) {
        Column(
            Modifier.fillMaxWidth().padding(Theme.Space.Large),
            verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
            ) {
                Column(Modifier.weight(Theme.Size.Weight), verticalArrangement = Arrangement.spacedBy(Theme.Space.Tiny)) {
                    WallpaperText(
                        if (downloadingCount > 0) "本地离线空间 · 下载队列 $downloadingCount 集" else "本地离线空间",
                        style = Theme.Type.Micro,
                        color = if (downloadingCount > 0) Theme.Colors.Accent else Theme.Colors.Muted,
                    )
                    WallpaperText(
                        "${formatSize(state.totalBytes)} · ${state.completedCount} 集可离线播",
                        style = Theme.Type.Title,
                        color = Theme.Colors.Text,
                        maxLines = 2,
                    )
                }
                if (state.records.isNotEmpty()) {
                    val clearTouch = rememberGlassTouchInteraction(enabled = true, tier = JellyPressTier.LIGHT)
                    val reduced = LocalReducedMotion.current
                    Box(
                        Modifier.heightIn(min = 44.dp)
                            .observeGlassTouch(clearTouch, cancelOnDrag = true)
                            .liquidGlassJelly(clearTouch, tier = JellyPressTier.LIGHT, reducedMotion = reduced)
                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                            .background(Theme.Colors.Danger.copy(alpha = .16f))
                            .hapticClickableWithTouch(touchOwner = clearTouch) { panelState.confirmClear = true }
                            .padding(horizontal = Theme.Space.Large),
                        contentAlignment = Alignment.Center,
                    ) {
                        AppText("清空", style = Theme.Type.Label, color = Theme.Colors.Danger)
                    }
                }
            }

            val storageHint = buildString {
                append(state.availableBytes?.let { "可用空间 ${formatSize(it)}" } ?: "下载容量取决于手机可用空间")
                append(" · 并行：")
                append(downloadConcurrencyLabel)
                if (activeDownload != null && activeDownload.bytesPerSecond > 0L) {
                    append(" · ")
                    append(formatSpeed(activeDownload.bytesPerSecond))
                }
            }
            WallpaperText(storageHint, style = Theme.Type.NumericCaption, color = Theme.Colors.Secondary)

            val actions = QueueAction.entries.filter { action -> state.records.any { action.accepts(it.status) } }
            if (actions.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                    actions.forEach { action ->
                        Box(
                            Modifier.weight(1f).heightIn(min = 44.dp)
                                .clip(RoundedCornerShape(Theme.Radius.Pill))
                                .background(Theme.Colors.AccentSurface.copy(alpha = 0.72f))
                                .hapticClickable { cache.applyQueueAction(action) },
                            contentAlignment = Alignment.Center,
                        ) {
                            AppText(action.label, style = Theme.Type.Label, color = Theme.Colors.Accent)
                        }
                    }
                }
            }

            Box(Modifier.fillMaxWidth().height(1.dp).background(Theme.Colors.Border.copy(alpha = .24f)))

            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
            ) {
                Column(Modifier.weight(Theme.Size.Weight), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val clearable = panelState.tempUsage?.clearableBytes
                    WallpaperText(
                        if (clearable == null) "正在统计临时缓存…"
                        else "临时播控与海报缓存 · ${formatSize(clearable)}",
                        style = Theme.Type.NumericCaption,
                        color = Theme.Colors.Text,
                        maxLines = 1,
                    )
                    WallpaperText(
                        panelState.tempNotice ?: "当前设置上限 $cacheLimitLabel · 清理不影响离线剧集",
                        style = Theme.Type.Micro,
                        color = if (panelState.tempNotice != null) Theme.Colors.Accent else Theme.Colors.Muted,
                        maxLines = 1,
                    )
                }
                val canClearTemp = !panelState.clearingTemp && (panelState.tempUsage == null || panelState.tempUsage!!.clearableBytes > 0L)
                Box(
                    Modifier.heightIn(min = 42.dp)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(
                            if (canClearTemp) Theme.Colors.AccentSurface.copy(alpha = 0.68f)
                            else Theme.Colors.Muted.copy(alpha = .12f),
                        )
                        .hapticClickable(enabled = canClearTemp) {
                            panelState.clearingTemp = true
                            panelState.tempNotice = null
                            scope.launch {
                                val freed = withContext(Dispatchers.IO) {
                                    AppStorageCleaner.clearTemporaryCaches(appContext)
                                }
                                panelState.tempUsage = withContext(Dispatchers.IO) { AppStorageCleaner.measure(appContext) }
                                cache.refreshAvailableSpace()
                                panelState.tempNotice = if (freed > 0L) "已释放 ${formatSize(freed)}" else "当前已无待清理缓存"
                                panelState.clearingTemp = false
                            }
                        }
                        .padding(horizontal = Theme.Space.Medium),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText(
                        when {
                            panelState.clearingTemp -> "清理中"
                            panelState.tempUsage != null && panelState.tempUsage!!.clearableBytes == 0L -> "已清理"
                            else -> "清理缓存"
                        },
                        style = Theme.Type.Caption,
                        color = if (canClearTemp) Theme.Colors.Accent else Theme.Colors.Muted,
                    )
                }
            }
        }
    }
}

@Composable
private fun OfflineGroupCard(
    group: OfflineRecordGroup,
    nextKey: String?,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    cache: OfflineCacheManager,
    motion: ScrollGlassMotion?,
    onDeleteMovie: () -> Unit,
    onDeleteRecord: (OfflineRecord) -> Unit,
    onOpenEpisode: (String, String, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val completedCount = group.records.count { it.status == OfflineStatus.COMPLETED }
    val activeCount = group.records.count { it.status == OfflineStatus.DOWNLOADING || it.pending }
    val firstPlayable = group.records.firstOrNull { it.status == OfflineStatus.COMPLETED }
    val canCollapse = group.records.size > 3

    ScrollGlassContainer(modifier, motion = motion) {
        Column(
            Modifier.fillMaxWidth().padding(Theme.Space.Large),
            verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
            ) {
                if (group.movie.poster.isNotBlank()) {
                    AssetImage(
                        group.movie.poster,
                        group.movie.title,
                        Modifier.width(Theme.ScrollGlass.CompactPosterWidth)
                            .aspectRatio(Theme.Size.CoverAspect)
                            .clip(RoundedCornerShape(Theme.Radius.Poster)),
                        contentScale = ContentScale.Crop,
                        alignment = HeroPosterAlignment,
                    )
                }
                Column(Modifier.weight(Theme.Size.Weight), verticalArrangement = Arrangement.spacedBy(Theme.Space.Tiny)) {
                    WallpaperText(group.movie.title, style = Theme.Type.Label, color = Theme.Colors.Text, maxLines = 2)
                    val summaryLine = buildString {
                        append("共 ${group.records.size} 集 · 已完 $completedCount")
                        if (activeCount > 0) append(" · ↓$activeCount")
                        append(" · ${formatSize(group.bytes)}")
                    }
                    WallpaperText(
                        summaryLine,
                        style = Theme.Type.NumericCaption,
                        color = Theme.Colors.Secondary,
                        maxLines = 1,
                    )
                }
                Box(
                    Modifier.heightIn(min = 44.dp)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(Theme.Colors.Danger.copy(alpha = .16f))
                        .hapticClickable(onClick = onDeleteMovie)
                        .padding(horizontal = Theme.Space.Medium),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText("删整剧", style = Theme.Type.Caption, color = Theme.Colors.Danger)
                }
            }

            if (canCollapse) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                ) {
                    Box(
                        Modifier.weight(1f)
                            .heightIn(min = 42.dp)
                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                            .background(Theme.Colors.Elevated.copy(alpha = if (Theme.isDark) 0.42f else 0.56f))
                            .hapticClickable(onClick = onToggleExpanded)
                            .padding(horizontal = Theme.Space.Medium),
                        contentAlignment = Alignment.Center,
                    ) {
                        AppText(
                            if (expanded) "收起剧集列表 ▴" else "展开全部 ${group.records.size} 集 ▾",
                            style = Theme.Type.Caption,
                            color = Theme.Colors.Secondary,
                        )
                    }
                    if (!expanded && firstPlayable != null) {
                        Box(
                            Modifier.heightIn(min = 42.dp)
                                .clip(RoundedCornerShape(Theme.Radius.Pill))
                                .background(Theme.Colors.AccentSurface)
                                .hapticClickable {
                                    onOpenEpisode(firstPlayable.movie.id, firstPlayable.routeId, firstPlayable.episode)
                                }
                                .padding(horizontal = Theme.Space.Medium),
                            contentAlignment = Alignment.Center,
                        ) {
                            AppText(
                                "播${firstPlayable.episodeName.ifBlank { "第${firstPlayable.episode}集" }}",
                                style = Theme.Type.Caption,
                                color = Theme.Colors.Accent,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            if (expanded || !canCollapse) {
                Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                    group.records.forEach { record ->
                        OfflineRecordRow(record, cache, record.cacheKey == nextKey, onDeleteRecord, onOpenEpisode)
                    }
                }
            }
        }
    }
}

/** 双层舒展单集缓存行：上层集数标题 + 44dp 主控按钮，下层进度条 + 完整状态网速 + 优先/安全删除，绝不挤压截断。 */
@Composable
private fun OfflineRecordRow(
    record: OfflineRecord,
    cache: OfflineCacheManager,
    next: Boolean,
    onDeleteRecord: (OfflineRecord) -> Unit,
    onOpenEpisode: (String, String, Int) -> Unit,
) {
    val playable = record.status == OfflineStatus.COMPLETED
    val rowShape = RoundedCornerShape(16.dp)
    val innerFill = Theme.Colors.Surface.copy(alpha = if (Theme.isDark) .32f else .52f)
    val innerBorder = if (playable) Theme.Colors.Accent.copy(alpha = .32f) else Theme.Glass.RimLight
    val epLabel = record.episodeName.ifBlank { "第${record.episode}集" }

    Column(
        Modifier.fillMaxWidth()
            .clip(rowShape)
            .background(innerFill)
            .border(Theme.Space.Hairline, innerBorder, rowShape)
            .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        // 上层：清晰完整的集数/线路标题 + 44dp 主控圆角胶囊
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
        ) {
            Column(
                Modifier.weight(Theme.Size.Weight)
                    .hapticClickable(enabled = playable) { onOpenEpisode(record.movie.id, record.routeId, record.episode) },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                WallpaperText(
                    epLabel,
                    style = Theme.Type.Label,
                    color = Theme.Colors.Text,
                    maxLines = 1,
                )
                if (record.routeName.isNotBlank()) {
                    WallpaperText(
                        record.routeName,
                        style = Theme.Type.Micro,
                        color = Theme.Colors.Muted,
                        maxLines = 1,
                    )
                }
            }
            Box(
                Modifier.heightIn(min = 44.dp)
                    .widthIn(min = 68.dp)
                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                    .background(
                        if (record.status == OfflineStatus.FAILED) Theme.Colors.Danger.copy(alpha = 0.16f)
                        else Theme.Colors.AccentSurface.copy(alpha = if (playable) .88f else .60f),
                    )
                    .hapticClickable {
                        when (record.status) {
                            OfflineStatus.QUEUED, OfflineStatus.WAITING, OfflineStatus.DOWNLOADING -> cache.pause(record.cacheKey)
                            OfflineStatus.PAUSED, OfflineStatus.FAILED -> cache.resume(record.cacheKey)
                            OfflineStatus.COMPLETED -> onOpenEpisode(record.movie.id, record.routeId, record.episode)
                        }
                    }
                    .padding(horizontal = Theme.Space.Medium),
                contentAlignment = Alignment.Center,
            ) {
                AppText(
                    recordActionLabel(record),
                    style = Theme.Type.Label,
                    color = if (record.status == OfflineStatus.FAILED) Theme.Colors.Danger else Theme.Colors.Accent,
                    maxLines = 1,
                )
            }
        }

        val progress = record.progress
        if (progress != null && record.status != OfflineStatus.COMPLETED) {
            ThinProgressFraction(progress.coerceIn(0f, 0.99f))
        }

        // 下层：完整状态/网速/大小信息 + 置顶优先 + 警示红删除
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
        ) {
            WallpaperText(
                if (next) {
                    if (record.status == OfflineStatus.WAITING) "队首 · ${offlineStatusLine(record)}" else "下一个下载 · ${formatSize(record.bytes)}"
                } else offlineStatusLine(record),
                style = Theme.Type.NumericMicro,
                color = when {
                    playable -> Theme.Colors.Accent
                    record.status == OfflineStatus.FAILED -> Theme.Colors.Danger
                    record.status == OfflineStatus.DOWNLOADING && record.bytesPerSecond > 0L -> Theme.Colors.Accent
                    else -> Theme.Colors.Secondary
                },
                maxLines = 2,
                modifier = Modifier.weight(1f),
            )
            if (record.pending && !next) {
                Box(
                    Modifier.heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(Theme.Colors.AccentSurface.copy(alpha = 0.45f))
                        .hapticClickable { cache.prioritize(record.cacheKey) }
                        .padding(horizontal = Theme.Space.Small),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText("置顶优先", style = Theme.Type.Micro, color = Theme.Colors.Accent)
                }
            }
            Box(
                Modifier.heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                    .background(Theme.Colors.Danger.copy(alpha = 0.12f))
                    .hapticClickable { onDeleteRecord(record) }
                    .padding(horizontal = Theme.Space.Small),
                contentAlignment = Alignment.Center,
            ) {
                AppText("删除", style = Theme.Type.Micro, color = Theme.Colors.Danger)
            }
        }
    }
}

internal data class OfflineRecordGroup(val movie: Movie, val records: List<OfflineRecord>) {
    val bytes: Long get() = records.sumOf { it.bytes }
}

internal fun groupedRecords(records: List<OfflineRecord>): List<OfflineRecordGroup> =
    records.groupBy { it.movie.id }
        .values
        .map { group ->
            OfflineRecordGroup(group.first().movie, group.sortedWith(compareBy({ it.routeName }, { it.episode })))
        }
        .sortedByDescending { group -> group.records.maxOf { it.updatedAt } }

private fun recordActionLabel(record: OfflineRecord): String = when (record.status) {
    OfflineStatus.QUEUED, OfflineStatus.WAITING, OfflineStatus.DOWNLOADING -> "暂停"
    OfflineStatus.PAUSED -> "继续"
    OfflineStatus.FAILED -> if (record.message?.contains("修复") == true) "修复下载" else "重试"
    OfflineStatus.COMPLETED -> "播放"
}

private fun offlineStatusLine(record: OfflineRecord): String = when (record.status) {
    OfflineStatus.QUEUED -> "排队等待 · ${formatSize(record.bytes)}"
    OfflineStatus.WAITING -> record.message ?: "等待可用网络"
    OfflineStatus.DOWNLOADING -> {
        val percent = record.downloadPercent?.let { " $it%" }.orEmpty()
        val speedPart = if (record.bytesPerSecond > 0L) " · ${formatSpeed(record.bytesPerSecond)}" else ""
        val connPart = when {
            record.throttled && record.activeConnections > 0 -> " · 源站限流 ${record.activeConnections}路"
            record.segmented && record.activeConnections > 1 -> " · IDM ${record.activeConnections}路"
            record.activeConnections > 1 -> " · ${record.activeConnections}路并行"
            else -> ""
        }
        "下载中$percent$speedPart$connPart · ${formatSize(record.bytes)}"
    }
    OfflineStatus.PAUSED -> "已暂停 · ${formatSize(record.bytes)}"
    OfflineStatus.COMPLETED -> "已缓存 · ${formatSize(record.bytes)}"
    OfflineStatus.FAILED -> "失败 · ${record.message ?: "点击重试"}"
}

internal fun formatSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> "%.2f GB".format(bytes.toDouble() / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> "%.1f MB".format(bytes.toDouble() / (1024.0 * 1024.0))
    bytes >= 1024L -> "%.0f KB".format(bytes.toDouble() / 1024.0)
    else -> "${bytes} B"
}

internal fun formatSpeed(bytesPerSecond: Long): String = when {
    bytesPerSecond >= 1_000_000L -> "%.1f MB/s".format(bytesPerSecond.toDouble() / 1_000_000.0)
    bytesPerSecond >= 1_000L -> "%.0f KB/s".format(bytesPerSecond.toDouble() / 1_000.0)
    else -> "${bytesPerSecond} B/s"
}
