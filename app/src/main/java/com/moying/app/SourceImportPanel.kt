package com.moying.app

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private enum class SourcePanelTab(val label: String) {
    MY_SOURCES("我的片源"),
    IMPORT("导入与直链"),
}

/** 片源筛选与延迟排序纯函数（支持关键字、仅看可用、按实测延迟升序）。 */
internal fun filterAndSortManagedSources(
    sources: List<TvBoxSource>,
    checks: Map<String, SourceCheckResult>,
    query: String,
    onlyAvailable: Boolean,
    sortByLatency: Boolean,
): List<TvBoxSource> {
    val needle = query.trim()
    val filtered = sources.filter { src ->
        val matchesQuery = needle.isEmpty() || src.name.contains(needle, ignoreCase = true)
        val matchesAvail = if (!onlyAvailable) true else {
            src.id == "local" || checks[src.id]?.status == SourceAvailability.AVAILABLE
        }
        matchesQuery && matchesAvail
    }
    if (!sortByLatency) return filtered
    return filtered.sortedWith(
        compareBy<TvBoxSource>(
            { src ->
                when {
                    src.id == "local" -> 2
                    checks[src.id]?.status == SourceAvailability.AVAILABLE -> 0
                    checks[src.id] == null -> 1
                    else -> 3
                }
            },
            { src ->
                val check = checks[src.id]
                if (check?.status == SourceAvailability.AVAILABLE && check.latencyMillis > 0L) check.latencyMillis
                else Long.MAX_VALUE
            },
        ),
    )
}

internal fun isFailedSourceCheck(result: SourceCheckResult?): Boolean =
    result != null && (
        result.status == SourceAvailability.FAILED ||
            result.status == SourceAvailability.EMPTY ||
            result.status == SourceAvailability.UNSUPPORTED
        )

@Composable
internal fun SourceImportPanel(
    repository: MovieRepository,
    state: HomeState,
    appearance: AppAppearanceState,
    onOpenMovie: (Movie, WatchHistory?) -> Unit,
    entry: MediaEntry,
    firstUse: Boolean,
    modifier: Modifier = Modifier,
    onDismiss: () -> Unit,
) {
    val tvBox = repository as? TvBoxMovieRepository
    val availabilityRepository = repository as? SourceAvailabilityRepository
    val importEnabled = !state.importBusy && !state.sourceCheckRunning
    val networkSourceCount = tvBox?.sources?.count { it.id != "local" } ?: 0
    var activeTab by rememberSaveable { mutableStateOf(if (firstUse || networkSourceCount == 0) SourcePanelTab.IMPORT else SourcePanelTab.MY_SOURCES) }
    var managingSources by rememberSaveable { mutableStateOf(false) }
    var sourceFilter by rememberSaveable { mutableStateOf("") }
    var onlyAvailable by rememberSaveable { mutableStateOf(false) }
    var sortByLatency by rememberSaveable { mutableStateOf(false) }
    var directLinkError by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingDeleteId by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmClearSources by rememberSaveable { mutableStateOf(false) }
    var confirmCleanFailed by rememberSaveable { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val reducedMotion = LocalReducedMotion.current
    val failedSourceIds = remember(tvBox?.sources, state.sourceChecks.toMap()) {
        tvBox?.sources.orEmpty()
            .filter { it.id != "local" && isFailedSourceCheck(state.sourceChecks[it.id]) }
            .map { it.id }
    }

    Column(
        modifier.fillMaxWidth()
            .animateContentSize(animationSpec = if (reducedMotion) snap() else spring(Spring.DampingRatioNoBouncy, 440f))
            .padding(Theme.Space.Page),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
    ) {
        Row(
            Modifier.fillMaxWidth().then(LocalSheetHeaderDrag.current),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            AppText("片源与导入", style = Theme.Type.Section, modifier = Modifier.weight(Theme.Size.Weight))
            if (tvBox != null && activeTab == SourcePanelTab.MY_SOURCES) {
                Box(
                    Modifier.heightIn(min = Theme.Size.Touch)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .hapticClickable(enabled = importEnabled) { managingSources = !managingSources }
                        .padding(horizontal = Theme.Space.Medium),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText(
                        if (managingSources) "完成" else "管理",
                        style = Theme.Type.Label,
                        color = if (managingSources) Theme.Colors.Accent else Theme.Colors.Secondary,
                    )
                }
            }
            IconAction("收起片源面板", Theme.IconPaths.Close, onDismiss)
        }

        if (tvBox != null) {
            MoyingSegmentedControl(
                options = SourcePanelTab.entries,
                selected = activeTab,
                labelOf = { tab ->
                    if (tab == SourcePanelTab.MY_SOURCES) "${tab.label} (${tvBox.sources.size})" else tab.label
                },
                onSelect = { activeTab = it },
                role = Role.Tab,
            )
        }

        if (tvBox != null && activeTab == SourcePanelTab.MY_SOURCES) {
        val feed = tvBox.defaultFeed
        val scope = rememberCoroutineScope()
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
            Column(Modifier.weight(1f)) {
                AppText("小盒 · 默认片源", style = Theme.Type.Label)
                AppText(feed.status, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 2)
            }
            PlayerChip(if (feed.enabled) "自动同步" else "已暂停", { feed.auto(!feed.enabled) },
                selected = feed.enabled, glass = true)
            PlayerChip("立即同步", { scope.launch { tvBox.refreshDefaultSites() } },
                enabled = importEnabled && !feed.busy, glass = true)
        }
            if (tvBox.sources.size > 4) {
                ImportField(
                    value = sourceFilter,
                    onChange = { sourceFilter = it },
                    label = "搜索已导入片源（共 ${tvBox.sources.size} 个）",
                    enabled = true,
                    placeholder = "输入站源名关键字快速定位…",
                    showClear = true,
                )
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlayerChip("仅看可用", { onlyAvailable = !onlyAvailable }, selected = onlyAvailable, glass = true)
                PlayerChip("按延迟排序", { sortByLatency = !sortByLatency }, selected = sortByLatency, glass = true)
                if (failedSourceIds.isNotEmpty() && importEnabled) {
                    Box(
                        Modifier.heightIn(min = 38.dp)
                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                            .background(Theme.Colors.Danger.copy(alpha = 0.16f))
                            .hapticClickable { confirmCleanFailed = true }
                            .padding(horizontal = Theme.Space.Medium),
                        contentAlignment = Alignment.Center,
                    ) {
                        AppText("清理失效源 (${failedSourceIds.size})", style = Theme.Type.Caption, color = Theme.Colors.Danger)
                    }
                }
            }

            val checksSnapshot = state.sourceChecks.toMap()
            val displayedSources = remember(tvBox.sources, checksSnapshot, sourceFilter, onlyAvailable, sortByLatency) {
                filterAndSortManagedSources(
                    sources = tvBox.sources,
                    checks = checksSnapshot,
                    query = sourceFilter,
                    onlyAvailable = onlyAvailable,
                    sortByLatency = sortByLatency,
                )
            }
            if (displayedSources.isEmpty()) {
                Box(
                    Modifier.fillMaxWidth()
                        .heightIn(min = 96.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(Theme.Glass.FieldFill.copy(alpha = 0.55f))
                        .padding(Theme.Space.Large),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText(
                        if (onlyAvailable) "暂无已检测可用的片源，点击下方「检测全部片源」测速" else "没有匹配的片源",
                        style = Theme.Type.Caption,
                        color = Theme.Colors.Secondary,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                ) {
                    items(displayedSources, key = { it.id }) { source ->
                        val selected = state.sourceId == source.id
                        val result = state.sourceChecks[source.id]
                        val pending = state.pendingSourceChecks[source.id]
                        val dotColor = when {
                            source.id == "local" -> Theme.Colors.Accent
                            pending != null -> Theme.Colors.Warning
                            result?.status == SourceAvailability.AVAILABLE && result.latencyMillis < 350L -> Theme.Colors.Success
                            result?.status == SourceAvailability.AVAILABLE -> Theme.Colors.Warning
                            isFailedSourceCheck(result) -> Theme.Colors.Danger
                            else -> Theme.Colors.Muted.copy(alpha = 0.55f)
                        }
                        val statusText = when {
                            pending == true -> "检测中…"
                            pending == false -> "排队中"
                            source.id == "local" -> "本地 · 无需联网"
                            result != null -> {
                                val latency = if (result.latencyMillis > 0L) " · ${result.latencyMillis} ms" else ""
                                "${availabilityLabel(result.status)}$latency"
                            }
                            else -> "未检测"
                        }
                        val rowShape = RoundedCornerShape(16.dp)
                        Row(
                            Modifier.fillMaxWidth()
                                .heightIn(min = 52.dp)
                                .clip(rowShape)
                                .background(
                                    if (selected) Theme.Colors.AccentSurface.copy(alpha = if (Theme.isDark) 0.58f else 0.72f)
                                    else Theme.Glass.FieldFill.copy(alpha = 0.62f),
                                )
                                .border(
                                    if (selected) 1.2.dp else Theme.Space.Hairline,
                                    if (selected) Theme.Colors.Accent else Theme.Colors.Border.copy(alpha = 0.55f),
                                    rowShape,
                                )
                                .hapticClickable(enabled = !state.importBusy) {
                                    tvBox.selectSource(source.id)
                                    state.selectSource(source.id)
                                }
                                .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Small),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            Box(
                                Modifier.size(8.dp)
                                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                                    .background(dotColor),
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                AppText(
                                    source.name,
                                    style = if (selected) Theme.Type.Label else Theme.Type.Body,
                                    color = if (selected) Theme.Colors.Accent else Theme.Colors.Text,
                                    maxLines = 1,
                                )
                                AppText(
                                    statusText,
                                    style = Theme.Type.NumericMicro,
                                    color = when {
                                        result?.status == SourceAvailability.AVAILABLE && pending == null -> Theme.Colors.Accent
                                        isFailedSourceCheck(result) -> Theme.Colors.Danger
                                        else -> Theme.Colors.Muted
                                    },
                                    maxLines = 1,
                                )
                            }
                            if (selected && !managingSources) {
                                AppIcon(Theme.IconPaths.Check, Modifier.size(16.dp), tint = Theme.Colors.Accent)
                            }
                            if (managingSources && source.id != "local") {
                                IconAction(
                                    "删除片源${source.name}",
                                    Theme.IconPaths.Trash,
                                    { pendingDeleteId = source.id },
                                    tint = Theme.Colors.Danger,
                                    enabled = importEnabled,
                                )
                            }
                        }
                    }
                }
            }

            if (managingSources && networkSourceCount > 0) {
                ActionButton(
                    "清空全部网络片源",
                    { confirmClearSources = true },
                    Modifier.fillMaxWidth(),
                    primary = false,
                    destructive = true,
                    enabled = importEnabled,
                )
            }

            if (availabilityRepository != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                    ActionButton("检测当前", {
                        tvBox.sources.firstOrNull { it.id == state.sourceId }?.let {
                            state.checkSources(availabilityRepository, listOf(it))
                        }
                    }, Modifier.weight(Theme.Size.Weight), primary = false, enabled = importEnabled)
                    ActionButton("检测全部", {
                        state.checkSources(availabilityRepository, tvBox.sources.toList())
                    }, Modifier.weight(Theme.Size.Weight), enabled = importEnabled)
                }
                if (state.sourceCheckRunning) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    ) {
                        AppText(
                            "测速中 ${state.sourceCheckCompleted} / ${state.sourceCheckTotal}",
                            style = Theme.Type.NumericCaption,
                            color = Theme.Colors.Secondary,
                            modifier = Modifier.weight(Theme.Size.Weight),
                        )
                        ActionButton("停止", state::cancelSourceChecks, primary = false)
                    }
                } else if (state.sourceCheckTotal > 0) {
                    AppText(
                        "${if (state.sourceCheckStopped) "已停止" else "检测完成"} ${state.sourceCheckCompleted}/${state.sourceCheckTotal} · 可用 ${state.sourceCheckAvailable} 个",
                        style = Theme.Type.NumericCaption,
                        color = Theme.Colors.Secondary,
                    )
                }
            }
            AppText("网络加速与预缓存策略可在「设置 → 片源」中调节。", style = Theme.Type.Micro, color = Theme.Colors.Muted)
        } else {
            // CapsulePanelHost 已提供纵向滚动。表单接收无限高度约束，不能再嵌套纵向滚动。
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
            ) {
                if (tvBox != null) {
                    AppText(if (firstUse) "粘贴链接后，确认再打开" else "订阅链接 / 片源文本", style = Theme.Type.Label)
                    ImportField(
                        value = state.importText,
                        onChange = { state.importText = it },
                        label = if (firstUse) "视频或订阅链接" else "粘贴 TVBox 订阅 URL、JSON、M3U 或源文本",
                        placeholder = "https://…",
                        enabled = importEnabled,
                        multiline = true,
                        showClear = true,
                        onPaste = {
                            val pasted = clipboard.getText()?.text?.trim().orEmpty()
                            if (pasted.isNotEmpty()) state.importText = pasted
                        },
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        ActionButton(if (state.importBusy) "正在识别…" else if (firstUse) "识别并打开" else "导入文本", {
                            entry.submit(state.importText)
                        }, Modifier.weight(Theme.Size.Weight), enabled = importEnabled && state.importText.isNotBlank())
                        ActionButton("选择文件", entry.document, Modifier.weight(Theme.Size.Weight), primary = false, enabled = importEnabled)
                    }
                    if (firstUse && SourceImport.validUrl(state.importText.trim())) {
                        PlayerChip("直接作为视频播放", {
                            val link = state.importText.trim()
                            val movie = repository.addSource(SourceImport.titleFromUrl(link), link)
                            if (movie == null) state.importMessage = "无法添加，请检查链接或本地片单容量"
                            else {
                                state.importText = ""
                                onOpenMovie(movie, repository.historyFor(movie.id))
                            }
                        }, enabled = importEnabled)
                    }
                    if (state.importBusy) {
                        AppText("正在读取并解析，完成后片源列表会自动更新。", style = Theme.Type.Caption, color = Theme.Colors.Accent)
                    }
                    state.importMessage?.let { AppText(it, style = Theme.Type.Caption, color = Theme.Colors.Accent) }
                    ActionButton("播放手机里的视频", entry.video, Modifier.fillMaxWidth(), primary = false, enabled = importEnabled)
                    AppText(
                        if (firstUse) "选择文件可导入片单或墨映备份。恢复备份前会再次确认。"
                        else "支持 JSON · M3U · M3U8 · TXT · XML，最大 ${SourceImport.MAX_BYTES / (1024 * 1024)} MiB，不兼容条目自动跳过。",
                        style = Theme.Type.Micro,
                        color = Theme.Colors.Muted,
                    )
                    Box(Modifier.fillMaxWidth().height(Theme.Space.Hairline).background(Theme.Colors.Border))
                }
                AppText("添加视频直链秒播", style = Theme.Type.Label)
                ImportField(state.sourceTitle, { state.sourceTitle = it }, "片名（可选）", enabled = importEnabled, showClear = true)
                ImportField(
                    value = state.sourceUrl,
                    onChange = {
                        state.sourceUrl = it
                        directLinkError = null
                    },
                    label = "视频地址（HTTP(S) · MP4 / M3U8）",
                    enabled = importEnabled,
                    showClear = true,
                    onPaste = {
                        val pasted = clipboard.getText()?.text?.trim().orEmpty()
                        if (pasted.isNotEmpty()) {
                            state.sourceUrl = pasted
                            directLinkError = null
                        }
                    },
                )
                directLinkError?.let { err ->
                    AppText(err, style = Theme.Type.Caption, color = Theme.Colors.Danger)
                }
                ActionButton("添加并播放", {
                    val added = repository.addSource(state.sourceTitle, state.sourceUrl)
                    if (added == null) {
                        directLinkError = "请输入有效的 HTTP(S) 视频地址（如 .mp4 / .m3u8）"
                    } else {
                        directLinkError = null
                        state.sourceTitle = ""
                        state.sourceUrl = ""
                        onOpenMovie(added, repository.historyFor(added.id))
                    }
                }, Modifier.fillMaxWidth(), enabled = importEnabled && state.sourceUrl.isNotBlank())
                AppText("网络加速与预缓存策略可在「设置 → 片源」中调节。", style = Theme.Type.Micro, color = Theme.Colors.Muted)
            }
        }
    }

    val source = tvBox?.sources?.firstOrNull { it.id == pendingDeleteId && it.id != "local" }
    if (tvBox != null && (source != null || (confirmClearSources && networkSourceCount > 0))) {
        val dismissDelete = {
            pendingDeleteId = null
            confirmClearSources = false
        }
        val fallbackNote = if (source != null && tvBox.selectedSourceId == source.id) {
            "删除后将切换到「${tvBox.sources.first { it.id != source.id }.name}」。"
        } else null
        GlassConfirmDialog(
            title = if (source == null) "清空全部网络片源？" else "删除片源？",
            body = if (source == null) {
                "将删除 $networkSourceCount 个网络片源，随后切换到「本地 / 直链」。已添加的直链、观看历史、收藏和离线缓存会保留。"
            } else {
                "确定删除「${source.name}」？观看历史和已添加的直链会保留，需要时可重新导入。"
            },
            secondaryNote = fallbackNote,
            confirmLabel = if (source == null) "确认清空" else "确认删除",
            confirmEnabled = importEnabled,
            onDismiss = dismissDelete,
            onConfirm = {
                val deleted = if (source == null) state.clearNetworkSources(tvBox) else state.deleteSource(tvBox, source.id)
                if (deleted) dismissDelete()
            },
        )
    }

    if (tvBox != null && confirmCleanFailed && failedSourceIds.isNotEmpty()) {
        GlassConfirmDialog(
            title = "批量清理 ${failedSourceIds.size} 个失效片源？",
            body = "将移除本次检测为失败、空目录或不兼容的片源，保留可用源与本地直链。",
            confirmLabel = "确认清理",
            confirmEnabled = importEnabled,
            onDismiss = { confirmCleanFailed = false },
            onConfirm = {
                failedSourceIds.forEach { id -> state.deleteSource(tvBox, id) }
                confirmCleanFailed = false
            },
        )
    }
}

/** 输入：仓库确认的检测状态；输出：不会将接口响应误称为影片可播放的简短标签。 */
private fun availabilityLabel(status: SourceAvailability): String = when (status) {
    SourceAvailability.AVAILABLE -> "接口可用"
    SourceAvailability.EMPTY -> "无有效样本"
    SourceAvailability.UNSUPPORTED -> "不兼容"
    SourceAvailability.FAILED -> "检测失败"
    SourceAvailability.LOCAL -> "本地 · 无需联网"
}

@Composable
private fun ImportField(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    enabled: Boolean,
    multiline: Boolean = false,
    placeholder: String? = null,
    showClear: Boolean = false,
    onPaste: (() -> Unit)? = null,
) {
    val fieldShape = RoundedCornerShape(16.dp)
    Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
        ) {
            AppText(label, style = Theme.Type.Caption, color = Theme.Colors.Secondary, modifier = Modifier.weight(1f))
            if (showClear && value.isNotEmpty() && enabled) {
                Box(
                    Modifier.heightIn(min = 38.dp)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .hapticClickable { onChange("") }
                        .padding(horizontal = Theme.Space.Small),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText("清空", style = Theme.Type.Caption, color = Theme.Colors.Muted)
                }
            }
            if (onPaste != null && enabled) {
                Box(
                    Modifier.heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(Theme.Colors.AccentSurface.copy(alpha = 0.55f))
                        .hapticClickable(onClick = onPaste)
                        .padding(horizontal = Theme.Space.Medium),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText("粘贴", style = Theme.Type.Caption, color = Theme.Colors.Accent)
                }
            }
        }
        Box(
            Modifier.fillMaxWidth()
                .heightIn(min = 52.dp)
                .clip(fieldShape)
                .background(Theme.Glass.FieldFill)
                .border(1.dp, Theme.Colors.Border, fieldShape)
                .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
            contentAlignment = if (multiline) Alignment.TopStart else Alignment.CenterStart,
        ) {
            if (value.isEmpty() && !placeholder.isNullOrBlank()) {
                AppText(placeholder, style = Theme.Type.Caption, color = Theme.Colors.Muted, maxLines = 1)
            }
            BasicTextField(
                value = value,
                onValueChange = onChange,
                enabled = enabled,
                textStyle = Theme.Type.Body.copy(color = Theme.Colors.Text),
                cursorBrush = SolidColor(Theme.Colors.Accent),
                singleLine = !multiline,
                maxLines = if (multiline) Theme.Size.ImportTextLines else Theme.Size.SingleLine,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            )
        }
    }
}
