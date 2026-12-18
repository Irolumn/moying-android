package com.moying.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 输入：主动缓存队列；输出：按影片分组的液态玻璃大卡列表，与历史记录同材质并支持独立高级调试。 */
@Composable
internal fun OfflineCacheContent(
    cache: OfflineCacheManager,
    modifier: Modifier = Modifier,
    motion: ScrollGlassMotion? = null,
    onOpenEpisode: (movieId: String, routeId: String, episode: Int) -> Unit,
) {
    val state = cache.state
    LaunchedEffect(cache) { cache.refreshAvailableSpace() }
    var confirmClear by remember { mutableStateOf(false) }
    var confirmMovie by remember { mutableStateOf<OfflineRecordGroup?>(null) }
    var confirmRecord by remember { mutableStateOf<OfflineRecord?>(null) }
    val groups = remember(state.records) { groupedRecords(state.records) }
    val nextKey = state.records.firstOrNull { it.pending }?.cacheKey

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium)) {
        // 饱满的存储概览玻璃卡：汇总占用、可离线集数与可用空间，并将清空操作内聚为轻量胶囊。
        ScrollGlassContainer(Modifier.fillMaxWidth(), motion = motion) {
            Column(
                Modifier.fillMaxWidth().heightIn(min = 104.dp).padding(Theme.Space.Large),
                verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium, Alignment.CenterVertically),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                ) {
                    Column(Modifier.weight(Theme.Size.Weight), verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                        WallpaperText("本地离线空间", style = Theme.Type.Micro, color = Theme.Colors.Muted)
                        WallpaperText(
                            "${formatSize(state.totalBytes)} · ${state.completedCount} 集可离线播放",
                            style = Theme.Type.Title,
                            color = Theme.Colors.Text,
                            maxLines = 2,
                        )
                    }
                    if (state.records.isNotEmpty()) {
                        val clearTouch = rememberGlassTouchInteraction(enabled = true, tier = JellyPressTier.LIGHT)
                        val reduced = LocalReducedMotion.current
                        Box(
                            Modifier.heightIn(min = 38.dp)
                                .observeGlassTouch(clearTouch, cancelOnDrag = true)
                                .liquidGlassJelly(clearTouch, tier = JellyPressTier.LIGHT, reducedMotion = reduced)
                                .clip(RoundedCornerShape(Theme.Radius.Pill))
                                .background(Theme.Colors.BatteryLow.copy(alpha = .16f))
                                .hapticClickableWithTouch(touchOwner = clearTouch) { confirmClear = true }
                                .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.XSmall),
                            contentAlignment = Alignment.Center,
                        ) {
                            AppText("清空", style = Theme.Type.Label, color = Theme.Colors.BatteryLow)
                        }
                    }
                }
                val context = LocalContext.current
                val appContext = context.applicationContext
                val scope = rememberCoroutineScope()
                var tempUsage by remember { mutableStateOf<AppCacheUsage?>(null) }
                var clearingTemp by remember { mutableStateOf(false) }
                var tempNotice by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(cache, state.records.size) {
                    tempUsage = withContext(Dispatchers.IO) { AppStorageCleaner.measure(appContext) }
                }
                val activeDownload = state.records.firstOrNull { it.status == OfflineStatus.DOWNLOADING }
                val concurrencyLabel = PlaybackNetworkPreferences.readDownloadConcurrency(context).label
                val cacheLimitLabel = CacheLimitTuning.formatLimitLabel(PlaybackNetworkPreferences.readCacheLimitMb(context))
                val storageHint = buildString {
                    append(state.availableBytes?.let { "手机可用空间 ${formatSize(it)}" } ?: "下载容量取决于手机可用空间")
                    append(" · 并行加速：")
                    append(concurrencyLabel)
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
                                Modifier.weight(1f).heightIn(min = Theme.Size.Touch)
                                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                                    .background(Theme.Colors.Accent.copy(alpha = .12f))
                                    .hapticClickable { cache.applyQueueAction(action) },
                                contentAlignment = Alignment.Center,
                            ) {
                                AppText(action.label, style = Theme.Type.Caption, color = Theme.Colors.Accent)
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
                        val clearable = tempUsage?.clearableBytes
                        WallpaperText(
                            if (clearable == null) "正在统计临时缓存…"
                            else "临时播放与海报缓存 · ${formatSize(clearable)}",
                            style = Theme.Type.NumericCaption,
                            color = Theme.Colors.Text,
                        )
                        WallpaperText(
                            tempNotice ?: "上限 $cacheLimitLabel，清理不影响已离线剧集",
                            style = Theme.Type.Micro,
                            color = if (tempNotice != null) Theme.Colors.Accent else Theme.Colors.Muted,
                        )
                    }
                    val canClearTemp = !clearingTemp && (tempUsage == null || tempUsage!!.clearableBytes > 0L)
                    val tempTouch = rememberGlassTouchInteraction(enabled = canClearTemp, tier = JellyPressTier.LIGHT)
                    val reduced = LocalReducedMotion.current
                    Box(
                        Modifier.heightIn(min = 34.dp)
                            .then(if (canClearTemp) Modifier.observeGlassTouch(tempTouch, cancelOnDrag = true) else Modifier)
                            .then(if (canClearTemp && !reduced) Modifier.liquidGlassJelly(tempTouch, tier = JellyPressTier.LIGHT) else Modifier)
                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                            .background(
                                if (canClearTemp) Theme.Colors.Accent.copy(alpha = .16f)
                                else Theme.Colors.Muted.copy(alpha = .12f),
                            )
                            .hapticClickableWithTouch(enabled = canClearTemp, touchOwner = tempTouch) {
                                clearingTemp = true
                                tempNotice = null
                                scope.launch {
                                    val freed = withContext(Dispatchers.IO) {
                                        AppStorageCleaner.clearTemporaryCaches(appContext)
                                    }
                                    tempUsage = withContext(Dispatchers.IO) { AppStorageCleaner.measure(appContext) }
                                    cache.refreshAvailableSpace()
                                    tempNotice = if (freed > 0L) "已释放 ${formatSize(freed)}" else "当前已无待清理缓存"
                                    clearingTemp = false
                                }
                            }
                            .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.XSmall),
                        contentAlignment = Alignment.Center,
                    ) {
                        AppText(
                            when {
                                clearingTemp -> "清理中"
                                tempUsage != null && tempUsage!!.clearableBytes == 0L -> "已清理"
                                else -> "清理缓存"
                            },
                            style = Theme.Type.Caption,
                            color = if (canClearTemp) Theme.Colors.Accent else Theme.Colors.Muted,
                        )
                    }
                }
            }
        }

        if (groups.isEmpty()) {
            ScrollGlassContainer(Modifier.fillMaxWidth(), motion = motion) {
                Column(
                    Modifier.fillMaxWidth().heightIn(min = Theme.ScrollGlass.MinHeight)
                        .padding(horizontal = Theme.ScrollGlass.ContentPadding, vertical = Theme.Space.XXLarge),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium, Alignment.CenterVertically),
                ) {
                    AppIcon(Theme.IconPaths.Download, tint = Theme.Colors.Muted)
                    WallpaperText(if (cache.indexUnavailable) "离线记录读取失败" else "暂无离线缓存", style = Theme.Type.Label, color = Theme.Colors.Secondary)
                    WallpaperText(
                        if (cache.indexUnavailable) "已保留本地文件并暂停下载。请重启墨映重试。"
                        else "可在播放页选集区点「缓存」选择剧集下载。",
                        style = Theme.Type.Caption, color = Theme.Colors.Muted,
                    )
                }
            }
        }

        // 每部已缓存影片以一张完整的液态玻璃大卡呈现；宽屏下统一按 LocalWindowLayout 断点双列编排，避免超宽拉条。
        val twoColumn = LocalWindowLayout.current.useTwoColumnCards && groups.size > 1
        Box(Modifier.fillMaxWidth()) {
            if (twoColumn) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium)) {
                    groups.chunked(2).forEach { pair ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                            verticalAlignment = Alignment.Top,
                        ) {
                            pair.forEach { group ->
                                OfflineGroupCard(
                                    group = group,
                                    nextKey = nextKey,
                                    cache = cache,
                                    motion = motion,
                                    onDeleteMovie = { confirmMovie = group },
                                    onDeleteRecord = { confirmRecord = it },
                                    onOpenEpisode = onOpenEpisode,
                                    modifier = Modifier.weight(Theme.Size.Weight),
                                )
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(Theme.Size.Weight))
                        }
                    }
                }
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium)) {
                    groups.forEach { group ->
                        OfflineGroupCard(
                            group = group,
                            nextKey = nextKey,
                            cache = cache,
                            motion = motion,
                            onDeleteMovie = { confirmMovie = group },
                            onDeleteRecord = { confirmRecord = it },
                            onOpenEpisode = onOpenEpisode,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }

    if (confirmClear) {
        GlassConfirmDialog(
            title = "清空离线缓存？",
            body = "将删除全部主动缓存和下载中的任务，释放 ${formatSize(state.totalBytes)} 空间。观看历史不受影响。",
            confirmLabel = "确认清空",
            onDismiss = { confirmClear = false },
            onConfirm = {
                cache.clearAll()
                confirmClear = false
            },
        )
    }
    confirmMovie?.let { group ->
        GlassConfirmDialog(
            title = "删除整剧缓存？",
            body = "将删除「${group.movie.title}」的全部已缓存集和下载任务，释放 ${formatSize(group.bytes)} 空间。",
            confirmLabel = "确认删除",
            onDismiss = { confirmMovie = null },
            onConfirm = {
                cache.deleteMovie(group.movie.id)
                confirmMovie = null
            },
        )
    }
    confirmRecord?.let { target ->
        val epTitle = target.episodeName.ifBlank { "第${target.episode}集" }
        GlassConfirmDialog(
            title = "删除单集缓存？",
            body = "将移除「${target.movie.title} · $epTitle」并释放 ${formatSize(target.bytes)} 本地空间。",
            confirmLabel = "确认删除",
            onDismiss = { confirmRecord = null },
            onConfirm = {
                cache.cancel(target.cacheKey)
                confirmRecord = null
            },
        )
    }
}

@Composable
private fun OfflineGroupCard(
    group: OfflineRecordGroup,
    nextKey: String?,
    cache: OfflineCacheManager,
    motion: ScrollGlassMotion?,
    onDeleteMovie: () -> Unit,
    onDeleteRecord: (OfflineRecord) -> Unit,
    onOpenEpisode: (String, String, Int) -> Unit,
    modifier: Modifier = Modifier,
) {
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
                    )
                }
                Column(Modifier.weight(Theme.Size.Weight), verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                    WallpaperText(group.movie.title, style = Theme.Type.Label, color = Theme.Colors.Text, maxLines = 2)
                    WallpaperText(
                        "${group.records.size} 集 · ${formatSize(group.bytes)}",
                        style = Theme.Type.Caption,
                        color = Theme.Colors.Secondary,
                        maxLines = 1,
                    )
                }
                val delMovieTouch = rememberGlassTouchInteraction(enabled = true, tier = JellyPressTier.LIGHT)
                val reduced = LocalReducedMotion.current
                Box(
                    Modifier.heightIn(min = 42.dp)
                        .observeGlassTouch(delMovieTouch, cancelOnDrag = true)
                        .liquidGlassJelly(delMovieTouch, tier = JellyPressTier.LIGHT, reducedMotion = reduced)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(Theme.Colors.Danger.copy(alpha = .16f))
                        .hapticClickableWithTouch(touchOwner = delMovieTouch, onClick = onDeleteMovie)
                        .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.XSmall),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText("删整剧", style = Theme.Type.Caption, color = Theme.Colors.Danger)
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                group.records.forEach { record ->
                    OfflineRecordRow(record, cache, record.cacheKey == nextKey, onDeleteRecord, onOpenEpisode)
                }
            }
        }
    }
}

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
    val innerFill = Theme.Colors.Surface.copy(alpha = if (Theme.isDark) .26f else .44f)
    val innerBorder = if (playable) Theme.Colors.Accent.copy(alpha = .32f) else Theme.Glass.RimLight
    Column(
        Modifier.fillMaxWidth()
            .clip(rowShape)
            .background(innerFill)
            .border(Theme.Space.Hairline, innerBorder, rowShape)
            .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
    ) {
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
                    "${record.episodeName.ifBlank { "第${record.episode}集" }} · ${record.routeName}",
                    style = Theme.Type.Label,
                    maxLines = Theme.Size.SingleLine,
                )
                WallpaperText(
                    if (next) {
                        if (record.status == OfflineStatus.WAITING) "队首 · ${offlineStatusLine(record)}" else "下一个下载"
                    } else offlineStatusLine(record),
                    style = Theme.Type.NumericMicro,
                    color = when {
                        playable -> Theme.Colors.Accent
                        record.status == OfflineStatus.FAILED -> Theme.Colors.Danger
                        record.status == OfflineStatus.DOWNLOADING && record.bytesPerSecond > 0L -> Theme.Colors.Accent
                        else -> Theme.Colors.Muted
                    },
                    maxLines = 2,
                )
            }
            if (record.pending && !next) {
                Box(
                    Modifier.heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .hapticClickable { cache.prioritize(record.cacheKey) }
                        .padding(horizontal = Theme.Space.Small),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText("优先", style = Theme.Type.Caption, color = Theme.Colors.Accent)
                }
            }
            val actionTouch = rememberGlassTouchInteraction(enabled = true, tier = JellyPressTier.LIGHT)
            val reduced = LocalReducedMotion.current
            Box(
                Modifier.heightIn(min = 40.dp)
                    .observeGlassTouch(actionTouch, cancelOnDrag = true)
                    .liquidGlassJelly(actionTouch, tier = JellyPressTier.LIGHT, reducedMotion = reduced)
                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                    .background(Theme.Colors.AccentSurface.copy(alpha = if (playable) .84f else .56f))
                    .hapticClickableWithTouch(touchOwner = actionTouch) {
                        when (record.status) {
                            OfflineStatus.QUEUED, OfflineStatus.WAITING, OfflineStatus.DOWNLOADING -> cache.pause(record.cacheKey)
                            OfflineStatus.PAUSED, OfflineStatus.FAILED -> cache.resume(record.cacheKey)
                            OfflineStatus.COMPLETED -> onOpenEpisode(record.movie.id, record.routeId, record.episode)
                        }
                    }.padding(horizontal = Theme.Space.Medium),
                contentAlignment = Alignment.Center,
            ) {
                AppText(recordActionLabel(record), style = Theme.Type.Caption, color = Theme.Colors.Accent)
            }
            IconAction("删除${record.movie.title}第${record.episode}集缓存", Theme.IconPaths.Trash, { onDeleteRecord(record) }, tint = Theme.Colors.Danger)
        }
        val progress = record.progress
        if (record.status == OfflineStatus.DOWNLOADING && progress != null) {
            ThinProgressFraction(progress.coerceIn(0f, 0.99f))
        }
    }
}

private data class OfflineRecordGroup(val movie: Movie, val records: List<OfflineRecord>) {
    val bytes: Long get() = records.sumOf { it.bytes }
}

private fun groupedRecords(records: List<OfflineRecord>): List<OfflineRecordGroup> =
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
    OfflineStatus.QUEUED -> "排队中"
    OfflineStatus.WAITING -> record.message ?: "等待网络"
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
    OfflineStatus.FAILED -> "失败 · ${record.message ?: "点击继续重试"}"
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
