package com.moying.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

internal enum class SettingsTab(val label: String) {
    APPEARANCE("外观"),
    PLAYBACK("播放"),
    SOURCES_NETWORK("片源"),
    STORAGE_ABOUT("存储"),
}

private enum class SettingsSubpage(val title: String) {
    STYLE_PACKS("主题套装"),
    BACKGROUND("背景与壁纸"),
    SKIN("滑块与图标"),
    GLASS("液态玻璃"),
    PROXY("网络加速"),
    UPDATE_MIRRORS("高级下载源"),
}

/** 4 大清晰分组设置面板：外观｜播放｜片源｜存储，独立保留各 Tab 滚动位并支持单层子页渐进披露。 */
@Composable
fun AppearancePanelContent(
    appearance: AppAppearanceState,
    message: String? = null,
    onDismiss: () -> Unit,
    onChooseImage: () -> Unit,
    onReset: () -> Unit,
    onExportBackup: (() -> Unit)? = null,
    onImportBackup: (() -> Unit)? = null,
    backupStatus: String? = null,
    updateController: AppUpdateController? = null,
    onRequestNotificationPermission: (() -> Unit)? = null,
    onClearNotInterested: (() -> Unit)? = null,
    notInterestedCount: Int = 0,
    onOpenSources: (() -> Unit)? = null,
    ready: Boolean = true,
    previewMovie: Movie? = null,
) {
    var activeTab by rememberSaveable { mutableStateOf(SettingsTab.APPEARANCE) }
    var subpage by rememberSaveable { mutableStateOf<SettingsSubpage?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    val appearanceScroll = rememberScrollState()
    val playbackScroll = rememberScrollState()
    val networkScroll = rememberScrollState()
    val storageScroll = rememberScrollState()
    val reducedMotion = LocalReducedMotion.current
    // 将临时缓存统计与清理任务提升至整个设置面板生命周期，切换 Tab 时不会取消正在执行的清理或丢失释放提示。
    val appContext = LocalContext.current.applicationContext
    val proxyManager = remember(appContext) { ProxyAcceleratorManager.get(appContext) }
    val panelScope = rememberCoroutineScope()
    var cacheUsage by remember { mutableStateOf<AppCacheUsage?>(null) }
    var clearingCache by remember { mutableStateOf(false) }
    var clearNotice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(appContext, activeTab) {
        if (activeTab == SettingsTab.STORAGE_ABOUT && !clearingCache) {
            cacheUsage = withContext(Dispatchers.IO) { AppStorageCleaner.measure(appContext) }
        }
    }
    fun triggerClearCache() {
        if (clearingCache) return
        clearingCache = true
        clearNotice = null
        panelScope.launch {
            val freed = withContext(Dispatchers.IO) { AppStorageCleaner.clearTemporaryCaches(appContext) }
            cacheUsage = withContext(Dispatchers.IO) { AppStorageCleaner.measure(appContext) }
            OfflineCacheManager.get(appContext).refreshAvailableSpace()
            clearNotice = if (freed > 0L) "已释放 ${formatSize(freed)} 临时缓存" else "当前已无待清理缓存"
            clearingCache = false
        }
    }
    fun applyCacheLimitMb(limitMb: Int) {
        val safeMb = CacheLimitTuning.normalizeLimitMb(limitMb)
        appearance.setCacheLimitMb(safeMb)
        panelScope.launch {
            val freed = withContext(Dispatchers.IO) { AppStorageCleaner.applyCacheLimit(appContext, safeMb) }
            cacheUsage = withContext(Dispatchers.IO) { AppStorageCleaner.measure(appContext) }
            OfflineCacheManager.get(appContext).refreshAvailableSpace()
            val label = CacheLimitTuning.formatLimitLabel(safeMb)
            clearNotice = if (freed > 0L) {
                "上限已调至 $label，已自动淘汰 ${formatSize(freed)} 最旧缓存"
            } else {
                "上限已设为 $label，超出后将自动清理最旧缓存"
            }
        }
    }
    val detentControl = LocalSheetDetentControl.current
    LaunchedEffect(subpage) {
        if (subpage != null) detentControl?.expandToLarge()
    }
    BackHandler(enabled = ready && subpage != null) { subpage = null }

    Column(
        Modifier.fillMaxWidth()
            .animateContentSize(
                animationSpec = if (reducedMotion) snap() else spring(Spring.DampingRatioNoBouncy, 440f),
            ),
    ) {
        Row(
            Modifier.fillMaxWidth()
                .then(LocalSheetHeaderDrag.current)
                .padding(start = if (subpage != null) Theme.Space.Small else Theme.Space.Page, end = Theme.Space.Medium, top = Theme.Space.Medium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
        ) {
            if (subpage != null) {
                IconAction("返回设置", Theme.IconPaths.Back, { subpage = null }, cancelOnDrag = true)
            }
            AppText(
                subpage?.title ?: "设置",
                style = Theme.Type.PageTitle,
                modifier = Modifier.weight(1f),
            )
            AmbientGlassSurface(
                shape = RoundedCornerShape(Theme.Radius.Pill),
                style = CatalogGlassStyle.SCROLL,
                pressDeformation = true,
                pressTier = JellyPressTier.LIGHT,
            ) {
                IconAction("关闭设置", Theme.IconPaths.Close, onDismiss, jelly = false, cancelOnDrag = false)
            }
        }

        val currentSubpage = subpage
        if (currentSubpage != null) {
            when (currentSubpage) {
                SettingsSubpage.GLASS -> GlassSettingsContent(appearance)
                SettingsSubpage.STYLE_PACKS -> StylePacksSubpage(appearance, previewMovie)
                SettingsSubpage.BACKGROUND -> BackgroundSubpage(appearance, onChooseImage)
                SettingsSubpage.SKIN -> SkinSubpage(appearance)
                SettingsSubpage.PROXY -> ProxySettingsSubpage(proxyManager)
                SettingsSubpage.UPDATE_MIRRORS -> updateController?.let { UpdateMirrorsSubpage(it) }
            }
            return@Column
        }

        SettingsTabBar(
            selected = activeTab,
            onSelect = { activeTab = it },
            modifier = Modifier.padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small),
        )

        AnimatedContent(
            targetState = activeTab,
            transitionSpec = {
                if (reducedMotion) fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                else fadeIn(tween(180)) togetherWith fadeOut(tween(120))
            },
            label = "settings-tab-content",
        ) { tab ->
            when (tab) {
                SettingsTab.APPEARANCE -> AppearanceTabBody(
                    appearance = appearance,
                    scrollState = appearanceScroll,
                    message = message,
                    onOpenSubpage = { subpage = it },
                    onRequestReset = { confirmReset = true },
                )
                SettingsTab.PLAYBACK -> PlaybackTabBody(
                    appearance = appearance,
                    scrollState = playbackScroll,
                    onRequestNotificationPermission = onRequestNotificationPermission,
                    onClearNotInterested = onClearNotInterested,
                    notInterestedCount = notInterestedCount,
                )
                SettingsTab.SOURCES_NETWORK -> SourcesNetworkTabBody(
                    appearance = appearance,
                    scrollState = networkScroll,
                    proxyBadge = proxyManager.badgeLabel(),
                    onOpenProxy = { subpage = SettingsSubpage.PROXY },
                    onOpenSources = onOpenSources,
                )
                SettingsTab.STORAGE_ABOUT -> StorageAboutTabBody(
                    appearance = appearance,
                    scrollState = storageScroll,
                    cacheUsage = cacheUsage,
                    clearingCache = clearingCache,
                    clearNotice = clearNotice,
                    onClearCache = ::triggerClearCache,
                    onSelectCacheLimit = ::applyCacheLimitMb,
                    onExportBackup = onExportBackup,
                    onImportBackup = onImportBackup,
                    backupStatus = backupStatus,
                    updateController = updateController,
                    onOpenUpdateMirrors = { subpage = SettingsSubpage.UPDATE_MIRRORS },
                )
            }
        }
    }

    if (confirmReset) {
        GlassConfirmDialog(
            title = "恢复默认外观？",
            body = "仅重置深浅模式、主题套装、壁纸、皮肤及液态玻璃参数，不影响观看历史、收藏、片源、离线下载与播放设置。",
            confirmLabel = "确认恢复",
            onDismiss = { confirmReset = false },
            onConfirm = {
                confirmReset = false
                onReset()
            },
        )
    }
}

@Composable
private fun SettingsTabBar(
    selected: SettingsTab,
    onSelect: (SettingsTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    MoyingSegmentedControl(
        options = SettingsTab.entries,
        selected = selected,
        labelOf = { it.label },
        onSelect = onSelect,
        modifier = modifier,
        role = Role.Tab,
    )
}

@Composable
private fun AppearanceTabBody(
    appearance: AppAppearanceState,
    scrollState: androidx.compose.foundation.ScrollState,
    message: String?,
    onOpenSubpage: (SettingsSubpage) -> Unit,
    onRequestReset: () -> Unit,
) {
    val swatch = Theme.previewSwatchFor(appearance.stylePack)
    Column(
        Modifier.fillMaxWidth().verticalScroll(scrollState).padding(Theme.Space.Large),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
    ) {
        AppearanceSection("显示模式") {
            ThemeSelector(appearance.themeMode, appearance::setThemeMode)
        }
        AppearanceSection("主题套装") {
            Row(
                Modifier.fillMaxWidth()
                    .heightIn(min = 66.dp)
                    .hapticClickable(pressScale = false) { onOpenSubpage(SettingsSubpage.STYLE_PACKS) }
                    .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
            ) {
                val packAsset = appearance.stylePack.wallpaperAsset
                val swatchColors = if (swatch != null) {
                    if (Theme.isDark) listOf(swatch.darkBg, swatch.darkAccent.copy(alpha = 0.72f), swatch.darkCard)
                    else listOf(swatch.lightBg, swatch.lightAccent.copy(alpha = 0.72f), swatch.lightCard)
                } else {
                    listOf(Theme.Colors.Background, Theme.Colors.Accent.copy(alpha = 0.72f), Theme.Colors.Elevated)
                }
                Box(
                    Modifier.size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Brush.linearGradient(swatchColors))
                        .border(Theme.Space.Hairline, Theme.Glass.RimLight, RoundedCornerShape(12.dp)),
                ) {
                    if (packAsset != null) {
                        AssetImage(packAsset, appearance.stylePack.label, Modifier.fillMaxSize())
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    AppText(appearance.stylePack.label, style = Theme.Type.Body)
                    AppText("共 ${AppStylePack.entries.size} 款 · 三款新主题与经典套装", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                }
                AppText("更换", style = Theme.Type.Caption, color = Theme.Colors.Accent)
                AppIcon(Theme.IconPaths.Chevron, Modifier.size(16.dp), tint = Theme.Colors.Secondary)
            }
        }
        AppearanceSection("个性化定制") {
            MoyingSwitch(
                label = "影院首页",
                subtitle = "推荐页展示轮播大图，关闭后恢复经典首页",
                checked = appearance.cinemaHome,
                onCheckedChange = appearance::chooseCinemaHome,
            )
            SettingsDivider()
            SettingsNavigationRow(
                title = "背景与壁纸",
                subtitle = "样式、内置壁纸与柔化暗角",
                value = backgroundSummary(appearance),
                onClick = { onOpenSubpage(SettingsSubpage.BACKGROUND) },
            )
            SettingsDivider()
            SettingsNavigationRow(
                title = "滑块与图标",
                subtitle = "播放进度条皮肤与图标风格",
                value = "${appearance.sliderSkin.label} · ${appearance.iconPack.label}",
                onClick = { onOpenSubpage(SettingsSubpage.SKIN) },
            )
            SettingsDivider()
            SettingsNavigationRow(
                title = "液态玻璃",
                subtitle = "场景预设、底栏折射与分区参数",
                value = if (appearance.navigationGlassEnabled) "底栏折射已开" else "底栏折射已关",
                onClick = { onOpenSubpage(SettingsSubpage.GLASS) },
            )
        }
        message?.let { AppText(it, style = Theme.Type.Caption, color = Theme.Colors.Accent) }
        AmbientGlassSurface(
            Modifier.align(Alignment.End),
            shape = RoundedCornerShape(Theme.Radius.Pill),
            style = CatalogGlassStyle.SCROLL,
            pressDeformation = true,
            pressTier = JellyPressTier.LIGHT,
        ) {
            Box(
                Modifier.heightIn(min = Theme.Size.Touch)
                    .hapticClickable(onClick = onRequestReset)
                    .padding(horizontal = Theme.Space.Large),
                contentAlignment = Alignment.Center,
            ) {
                AppText("恢复默认外观", style = Theme.Type.Label, color = Theme.Colors.Secondary)
            }
        }
    }
}

@Composable
private fun PlaybackTabBody(
    appearance: AppAppearanceState,
    scrollState: androidx.compose.foundation.ScrollState,
    onRequestNotificationPermission: (() -> Unit)? = null,
    onClearNotInterested: (() -> Unit)? = null,
    notInterestedCount: Int = 0,
) {
    val appContext = LocalContext.current.applicationContext
    var globalAutoSkipIntro by remember(appContext) { mutableStateOf(IntroSkipPreferences.readGlobalAutoSkip(appContext)) }
    var globalAutoDetectNext by remember(appContext) { mutableStateOf(IntroSkipPreferences.readGlobalAutoDetectNext(appContext)) }
    Column(
        Modifier.fillMaxWidth().verticalScroll(scrollState).padding(Theme.Space.Large),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
    ) {
        AppearanceSection("播放行为") {
            MoyingSwitch(
                label = "收藏追剧提醒",
                subtitle = "回到前台时在非计费网络检查 CMS 收藏，有新集时提醒未看集数",
                checked = appearance.checkFavorites,
                onCheckedChange = appearance::chooseFavoriteChecks,
            )
            SettingsDivider()
            MoyingSwitch(
                label = "追剧系统通知提醒",
                subtitle = "检测到收藏剧集更新新集时发送系统通知，点击直达续播",
                checked = appearance.seriesNotify,
                onCheckedChange = { enabled ->
                    appearance.setSeriesNotify(enabled)
                    if (enabled) onRequestNotificationPermission?.invoke()
                },
            )
            SettingsDivider()
            MoyingSwitch(
                label = "卡顿 / 失效自动换源",
                subtitle = "持续缓冲超时或线路报错时自动切换到可用线路并恢复进度",
                checked = appearance.autoSwitchSource,
                onCheckedChange = appearance::setAutoSwitchSource,
            )
            SettingsDivider()
            MoyingSwitch(
                label = "播完自动连播下一集",
                subtitle = "剧集播完或跳过片尾时自动倒计时切集",
                checked = appearance.autoPlayNext,
                onCheckedChange = appearance::setAutoPlayNext,
            )
            SettingsDivider()
            MoyingSwitch(
                label = "切回桌面自动小窗",
                subtitle = "播放中退回桌面自动打开悬浮小窗",
                checked = appearance.autoPipOnLeave,
                onCheckedChange = appearance::setAutoPipOnLeave,
            )
        }
        AppearanceSection("片头跳过偏好") {
            MoyingSwitch(
                label = "新剧集默认自动跳过片头",
                subtitle = "当剧集已识别或手动设置片头结束点时自动快进跳过",
                checked = globalAutoSkipIntro,
                onCheckedChange = { enabled ->
                    globalAutoSkipIntro = enabled
                    IntroSkipPreferences.writeGlobalAutoSkip(appContext, enabled)
                },
            )
            SettingsDivider()
            MoyingSwitch(
                label = "临近看完时自动识别下一集片头",
                subtitle = "仅在非计费网络静默比对相邻两集音频，不打断当前播放",
                checked = globalAutoDetectNext,
                onCheckedChange = { enabled ->
                    globalAutoDetectNext = enabled
                    IntroSkipPreferences.writeGlobalAutoDetectNext(appContext, enabled)
                },
            )
        }
        if (onClearNotInterested != null && notInterestedCount > 0) {
            AppearanceSection("智能推荐偏好") {
                SettingsNavigationRow(
                    title = "清空「不感兴趣」列表",
                    subtitle = "已隐藏 $notInterestedCount 部影片，清空后恢复正常推荐",
                    value = "重置",
                    onClick = onClearNotInterested,
                )
            }
        }
        AppearanceSection("手势操控") {
            HoldSpeedSelector(appearance.holdSpeed, appearance::setHoldSpeed)
            SettingsDivider()
            MoyingSwitch(
                label = "双击两侧快退 / 快进",
                subtitle = "开启后画面中间双击仍为暂停/播放",
                checked = appearance.doubleTapSeekEnabled,
                onCheckedChange = appearance::setDoubleTapSeekEnabled,
            )
            if (appearance.doubleTapSeekEnabled) {
                Box(Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small)) {
                    MoyingSegmentedControl(
                        options = PlayerSeekPolicy.seconds,
                        selected = appearance.doubleTapStepSeconds,
                        labelOf = { "${it} 秒" },
                        onSelect = appearance::setDoubleTapStep,
                    )
                }
            }
        }
        AppearanceSection("解码与内核") {
            PlaybackEngineSelector(appearance.playbackEngine) { engine ->
                appearance.setPlaybackEngine(engine)
                PlaybackSession.get(appContext).controller.switchEngine(engine, persist = true)
            }
        }
    }
}

@Composable
private fun SourcesNetworkTabBody(
    appearance: AppAppearanceState,
    scrollState: androidx.compose.foundation.ScrollState,
    proxyBadge: String,
    onOpenProxy: () -> Unit,
    onOpenSources: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(scrollState).padding(Theme.Space.Large),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
    ) {
        if (onOpenSources != null) {
            AppearanceSection("片源管理") {
                SettingsNavigationRow(
                    title = "订阅片源与可用性管理",
                    subtitle = "导入 TVBox 多仓订阅、切换站源、测速筛源或直链秒播",
                    value = "打开片源",
                    onClick = onOpenSources,
                )
            }
        }
        AppearanceSection("网络加速") {
            SettingsNavigationRow(
                title = "网络加速（Hosts / Clash）",
                subtitle = "首选 Hosts/DoH 零中转提速，亦内置 Clash 订阅代理",
                value = proxyBadge,
                onClick = onOpenProxy,
            )
        }
        AppearanceSection("在线播放预缓") {
            MoyingSwitch(
                label = "仅 Wi-Fi 预缓存",
                subtitle = "移动数据下仅按当前播放进度缓存",
                checked = appearance.wifiOnlyPrecache,
                onCheckedChange = appearance::setWifiOnlyPrecache,
            )
            SettingsDivider()
            MoyingSwitch(
                label = "多路并行缓冲",
                subtitle = "Wi-Fi 播放时 6 路并发预缓冲，减少卡顿与拖进度等待",
                checked = appearance.multiStreamBuffer,
                onCheckedChange = appearance::setMultiStreamBuffer,
            )
            SettingsDivider()
            MoyingSwitch(
                label = "下一集预取",
                subtitle = "Wi-Fi 且当前集缓冲充足时提前准备下一集",
                checked = appearance.nextEpisodePrefetch,
                onCheckedChange = appearance::setNextEpisodePrefetch,
            )
        }
        AppearanceSection("离线下载并发") {
            DownloadConcurrencySelector(appearance.downloadConcurrency, appearance::setDownloadConcurrency)
        }
    }
}

@Composable
private fun StorageAboutTabBody(
    appearance: AppAppearanceState,
    scrollState: androidx.compose.foundation.ScrollState,
    cacheUsage: AppCacheUsage?,
    clearingCache: Boolean,
    clearNotice: String?,
    onClearCache: () -> Unit,
    onSelectCacheLimit: (Int) -> Unit,
    onExportBackup: (() -> Unit)? = null,
    onImportBackup: (() -> Unit)? = null,
    backupStatus: String? = null,
    updateController: AppUpdateController? = null,
    onOpenUpdateMirrors: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(scrollState).padding(Theme.Space.Large),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
    ) {
        AppearanceSection("存储与缓存") {
            val usage = cacheUsage
            val limitMb = appearance.cacheLimitMb
            val limitLabel = CacheLimitTuning.formatLimitLabel(limitMb)
            val limitBytes = CacheLimitTuning.allocateCacheBudget(limitMb).totalMaxBytes
            val playbackColor = Theme.Colors.Accent
            val posterColor = if (Theme.isDark) Color(0xFFFFB84D) else Color(0xFFD98218)
            val tempColor = Theme.Colors.Muted
            val trackColor = Theme.Colors.Border.copy(alpha = if (Theme.isDark) 0.48f else 0.58f)

            Column(
                Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                ) {
                    Column(Modifier.weight(Theme.Size.Weight), verticalArrangement = Arrangement.spacedBy(Theme.Space.Tiny)) {
                        AppText("临时缓存占用", style = Theme.Type.Body)
                        AppText(
                            if (usage == null) "正在统计缓存占用…"
                            else "已用 ${formatSize(usage.clearableBytes)} / 上限 $limitLabel",
                            style = Theme.Type.NumericCaption,
                            color = Theme.Colors.Secondary,
                        )
                        AppText(
                            clearNotice ?: "超额自动按最旧淘汰，不影响离线剧集、片源与观看记录",
                            style = Theme.Type.Caption,
                            color = if (clearNotice != null) Theme.Colors.Accent else Theme.Colors.Muted,
                        )
                    }
                    val canClear = !clearingCache && (usage == null || usage.clearableBytes > 0L)
                    val pillShape = RoundedCornerShape(Theme.Radius.Pill)
                    AmbientGlassSurface(
                        shape = pillShape,
                        tint = if (canClear) Theme.Colors.AccentSurface else Theme.Glass.Fill,
                        lightResponse = canClear,
                        style = CatalogGlassStyle.OSHIN_CONTROL,
                        pressDeformation = canClear,
                        pressTier = JellyPressTier.LIGHT,
                    ) {
                        Box(
                            Modifier.heightIn(min = 38.dp)
                                .hapticClickable(enabled = canClear, pressScale = false, onClick = onClearCache)
                                .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.XSmall),
                            contentAlignment = Alignment.Center,
                        ) {
                            AppText(
                                when {
                                    clearingCache -> "清理中"
                                    usage != null && usage.clearableBytes == 0L -> "已清理"
                                    else -> "清理"
                                },
                                style = Theme.Type.Label,
                                color = if (canClear) Theme.Colors.Accent else Theme.Colors.Muted,
                            )
                        }
                    }
                }

                // 分项占比进度条：直观展示在线播放、海报与临时文件相对于所选上限的占用。
                Canvas(
                    Modifier.fillMaxWidth()
                        .height(8.dp)
                        .clip(RoundedCornerShape(Theme.Radius.Pill)),
                ) {
                    drawRect(trackColor)
                    if (usage != null && limitBytes > 0L) {
                        val denom = maxOf(limitBytes, usage.clearableBytes).toFloat()
                        var cursor = 0f
                        fun drawSegment(bytes: Long, color: Color) {
                            if (bytes <= 0L) return
                            val segWidth = (size.width * (bytes.toFloat() / denom))
                                .coerceAtLeast(3.dp.toPx())
                                .coerceAtMost((size.width - cursor).coerceAtLeast(0f))
                            if (segWidth > 0f) {
                                drawRect(color, topLeft = Offset(cursor, 0f), size = Size(segWidth, size.height))
                                cursor += segWidth
                            }
                        }
                        drawSegment(usage.playbackBytes, playbackColor)
                        drawSegment(usage.posterBytes, posterColor)
                        drawSegment(usage.tempBytes, tempColor)
                    }
                }

                if (usage != null) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        StorageBreakdownRow(playbackColor, "在线播放缓存", formatSize(usage.playbackBytes))
                        StorageBreakdownRow(posterColor, "海报缩略图缓存", formatSize(usage.posterBytes))
                        if (usage.tempBytes > 0L) {
                            StorageBreakdownRow(tempColor, "片头识别临时文件", formatSize(usage.tempBytes))
                        }
                        StorageBreakdownRow(
                            dotColor = Theme.Colors.Secondary.copy(alpha = 0.55f),
                            label = "离线下载剧集（独立保留）",
                            value = formatSize(usage.offlineBytes),
                            muted = true,
                        )
                    }
                }
            }

            SettingsDivider()
            CacheLimitSlider(
                currentLimitMb = limitMb,
                onCommitLimitMb = onSelectCacheLimit,
            )
        }
        if (onExportBackup != null && onImportBackup != null) {
            AppearanceSection("数据备份与迁移") {
                SettingsNavigationRow(
                    title = "导出完整备份",
                    subtitle = "覆盖全部 10 项：片源、历史、收藏与自定义片单、精彩书签、观影统计、片头设置、弹幕、网络代理、外观与播控（相册自定义壁纸需在新机重选）",
                    value = "JSON",
                    onClick = onExportBackup,
                )
                SettingsDivider()
                SettingsNavigationRow(
                    title = "从备份文件恢复",
                    subtitle = "导入先前导出的 JSON，支持换机与重装一键还原（不影响离线剧集文件）",
                    value = null,
                    onClick = onImportBackup,
                )
                if (!backupStatus.isNullOrBlank()) {
                    SettingsDivider()
                    AppText(
                        backupStatus,
                        modifier = Modifier.padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small),
                        style = Theme.Type.Caption,
                        color = Theme.Colors.Accent,
                    )
                }
            }
        }
        if (updateController != null) {
            AppUpdateSettingsSection(
                controller = updateController,
                onOpenAdvancedMirrors = onOpenUpdateMirrors,
            )
        }
        AppearanceSection("关于墨映") {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                verticalArrangement = Arrangement.spacedBy(Theme.Space.Tiny),
            ) {
                val ver = updateController?.let { "v${it.currentVersionName} (${it.currentVersionCode})" } ?: "墨映 3.0"
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    AppText("墨映 · Moying", style = Theme.Type.Body)
                    AppText(ver, style = Theme.Type.NumericCaption, color = Theme.Colors.Secondary)
                }
                AppText(
                    "无广告、零遥测的本地优先液态玻璃影院播放器，所有片源与观影数据仅保存在本机。",
                    style = Theme.Type.Caption,
                    color = Theme.Colors.Muted,
                )
            }
        }
    }
}

@Composable
internal fun SettingsNavigationRow(
    title: String,
    subtitle: String,
    value: String?,
    onClick: () -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val compact = maxWidth < 340.dp || fontScale > 1.15f
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = 60.dp)
                .hapticClickable(pressScale = false, onClick = onClick)
                .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                AppText(title, style = Theme.Type.Body)
                if (compact && !value.isNullOrBlank()) {
                    // 窄屏或大字号下同时保留说明与当前值，避免丢弃关键提示信息。
                    AppText(value, style = Theme.Type.Caption, color = Theme.Colors.Accent, maxLines = 2)
                    if (subtitle.isNotBlank()) {
                        AppText(subtitle, style = Theme.Type.Micro, color = Theme.Colors.Secondary, maxLines = 2)
                    }
                } else {
                    AppText(subtitle, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 2)
                }
            }
            if (!compact && !value.isNullOrBlank()) {
                AppText(
                    value,
                    style = Theme.Type.Caption,
                    color = Theme.Colors.Secondary,
                    maxLines = 1,
                    modifier = Modifier.widthIn(max = 156.dp),
                )
            }
            AppIcon(Theme.IconPaths.Chevron, Modifier.size(16.dp), tint = Theme.Colors.Secondary)
        }
    }
}

@Composable
internal fun AppearanceSection(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
        if (title != null) {
            AppText(
                title, modifier = Modifier.padding(start = Theme.Space.Small),
                style = Theme.Type.Label, color = Theme.Colors.Secondary,
            )
        }
        AmbientGlassSurface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            lightResponse = false,
            style = CatalogGlassStyle.SCROLL,
        ) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
private fun StorageBreakdownRow(
    dotColor: Color,
    label: String,
    value: String,
    muted: Boolean = false,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        Box(
            Modifier.size(8.dp)
                .clip(RoundedCornerShape(Theme.Radius.Pill))
                .background(dotColor),
        )
        AppText(
            label,
            style = Theme.Type.Caption,
            color = if (muted) Theme.Colors.Muted else Theme.Colors.Secondary,
            modifier = Modifier.weight(1f),
            maxLines = 1,
        )
        AppText(
            value,
            style = Theme.Type.NumericCaption,
            color = if (muted) Theme.Colors.Muted else Theme.Colors.Text,
            maxLines = 1,
        )
    }
}

@Composable
private fun CacheLimitSlider(
    currentLimitMb: Int,
    onCommitLimitMb: (Int) -> Unit,
) {
    val maxIndex = CacheLimitTuning.OptionsMb.lastIndex
    val savedIndex = CacheLimitTuning.indexForLimitMb(currentLimitMb)
    var previewIndex by remember(currentLimitMb) { mutableStateOf<Int?>(null) }
    val shownIndex = previewIndex ?: savedIndex
    val shownLimitMb = CacheLimitTuning.limitMbForIndex(shownIndex)
    val detentFractions = remember(maxIndex) {
        (0..maxIndex).map { it.toFloat() / maxIndex.coerceAtLeast(1).toFloat() }
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            AppText("最大临时缓存上限", style = Theme.Type.Body)
            AppText(
                CacheLimitTuning.formatLimitLabel(shownLimitMb),
                style = Theme.Type.NumericLabel,
                color = Theme.Colors.Accent,
            )
        }
        LiquidSlider(
            position = (shownIndex * 100L),
            duration = (maxIndex * 100L),
            onSeek = { raw ->
                val snapped = (raw / 100f).roundToInt().coerceIn(0, maxIndex)
                previewIndex = null
                onCommitLimitMb(CacheLimitTuning.limitMbForIndex(snapped))
            },
            contentLabel = "最大临时缓存上限",
            describeValue = { raw ->
                val snapped = (raw / 100f).roundToInt().coerceIn(0, maxIndex)
                CacheLimitTuning.formatLimitLabel(CacheLimitTuning.limitMbForIndex(snapped))
            },
            onPreviewChange = { raw ->
                previewIndex = raw?.let { (it / 100f).roundToInt().coerceIn(0, maxIndex) }
            },
            detentFractions = detentFractions,
            markerFractions = detentFractions,
            skin = SliderSkin.LIQUID_GLASS,
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            CacheLimitTuning.OptionsMb.forEachIndexed { idx, mb ->
                val active = idx == shownIndex
                AppText(
                    if (mb >= 1024) "${mb / 1024}G" else "${mb}M",
                    style = Theme.Type.NumericMicro,
                    color = if (active) Theme.Colors.Accent else Theme.Colors.Muted,
                )
            }
        }
    }
}

@Composable
internal fun SettingsDivider() {
    Spacer(Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large).height(Theme.Space.Hairline)
        .background(Theme.Colors.Border.copy(alpha = .55f)))
}
