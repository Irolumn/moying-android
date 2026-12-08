package com.moying.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToLong

private data class StylePackGroup(val title: String, val packs: List<AppStylePack>)

private enum class SettingsTab(val label: String) {
    APPEARANCE("外观"),
    PLAYBACK("播放"),
    NETWORK_STORAGE("网络与存储"),
}

private enum class SettingsSubpage(val title: String) {
    STYLE_PACKS("主题套装"),
    BACKGROUND("背景与壁纸"),
    SKIN("滑块与图标"),
    GLASS("液态玻璃"),
    ENGINE("播放内核"),
}

private val StylePackGroups = listOf(
    StylePackGroup(
        "二次元与动画",
        listOf(
            AppStylePack.SAKURA_ANIME, AppStylePack.CYBER_POP,
            AppStylePack.NEKO_STARLIGHT, AppStylePack.GOAT_AND_WOLF,
        ),
    ),
    StylePackGroup("动态光影", listOf(AppStylePack.CINEMA, AppStylePack.TIME)),
    StylePackGroup("纯色", listOf(AppStylePack.ORIGINAL, AppStylePack.OBSIDIAN, AppStylePack.WARM_PAPER)),
)

/** 分栏式设置面板：顶部「外观｜播放｜网络与存储」固定胶囊导航 + 最多一层子页渐进披露，清晰易找。 */
@Composable
fun AppearancePanelContent(
    appearance: AppAppearanceState,
    message: String? = null,
    onDismiss: () -> Unit,
    onChooseImage: () -> Unit,
    onReset: () -> Unit,
    ready: Boolean = true,
) {
    var activeTab by rememberSaveable { mutableStateOf(SettingsTab.APPEARANCE) }
    var subpage by rememberSaveable { mutableStateOf<SettingsSubpage?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    val appearanceScroll = rememberScrollState()
    val playbackScroll = rememberScrollState()
    val storageScroll = rememberScrollState()
    val reducedMotion = LocalReducedMotion.current
    // 将临时缓存统计与清理任务提升至整个设置面板生命周期，切换 Tab 时不会取消正在执行的清理或丢失释放提示。
    val appContext = LocalContext.current.applicationContext
    val panelScope = rememberCoroutineScope()
    var cacheUsage by remember { mutableStateOf<AppCacheUsage?>(null) }
    var clearingCache by remember { mutableStateOf(false) }
    var clearNotice by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(appContext, activeTab) {
        if (activeTab == SettingsTab.NETWORK_STORAGE && !clearingCache) {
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
    BackHandler(enabled = ready && subpage != null) { subpage = null }

    Column(Modifier.fillMaxWidth()) {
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
                SettingsSubpage.STYLE_PACKS -> StylePacksSubpage(appearance)
                SettingsSubpage.BACKGROUND -> BackgroundSubpage(appearance, onChooseImage)
                SettingsSubpage.SKIN -> SkinSubpage(appearance)
                SettingsSubpage.ENGINE -> PlaybackEngineSubpage(appearance)
            }
            return@Column
        }

        SettingsTabBar(
            selected = activeTab,
            onSelect = { activeTab = it },
            reducedMotion = reducedMotion,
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
                    onOpenEngine = { subpage = SettingsSubpage.ENGINE },
                )
                SettingsTab.NETWORK_STORAGE -> NetworkStorageTabBody(
                    appearance = appearance,
                    scrollState = storageScroll,
                    cacheUsage = cacheUsage,
                    clearingCache = clearingCache,
                    clearNotice = clearNotice,
                    onClearCache = ::triggerClearCache,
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
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
) {
    val feedback = LocalInteractionHaptics.current
    val pill = RoundedCornerShape(Theme.Radius.Pill)
    val trackHeight = 40.dp
    val trackInset = 3.dp
    BoxWithConstraints(
        modifier.fillMaxWidth().height(48.dp),
        contentAlignment = Alignment.Center,
    ) {
        val count = SettingsTab.entries.size
        val segmentWidth = (maxWidth - trackInset * 2) / count
        val thumbOffset by animateDpAsState(
            targetValue = trackInset + segmentWidth * selected.ordinal,
            animationSpec = if (reducedMotion) tween(0) else tween(180),
            label = "settings-tab-thumb",
        )
        Box(
            Modifier
                .fillMaxWidth()
                .height(trackHeight)
                .clip(pill)
                .background(Theme.Colors.Elevated.copy(alpha = if (Theme.isDark) 0.56f else 0.48f)),
        )
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .offset(x = thumbOffset)
                .width(segmentWidth)
                .height(trackHeight - trackInset * 2)
                .clip(pill)
                .background(Theme.Colors.AccentSurface),
        )
        Row(Modifier.fillMaxSize().padding(horizontal = trackInset).selectableGroup()) {
            SettingsTab.entries.forEach { tab ->
                val active = tab == selected
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(pill)
                        .selectable(
                            selected = active,
                            role = Role.Tab,
                            interactionSource = null,
                            indication = null,
                        ) {
                            if (!active) {
                                feedback.detent()
                                onSelect(tab)
                            }
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    AppText(
                        tab.label,
                        style = Theme.Type.Label,
                        color = if (active) Theme.Colors.Accent else Theme.Colors.Secondary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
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
                    AppText("共 ${AppStylePack.entries.size} 款套装 · 二次元、动态光影与纯色", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                }
                AppText("更换", style = Theme.Type.Caption, color = Theme.Colors.Accent)
                AppIcon(Theme.IconPaths.Chevron, Modifier.size(16.dp), tint = Theme.Colors.Secondary)
            }
        }
        AppearanceSection("个性化定制") {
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
    onOpenEngine: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(scrollState).padding(Theme.Space.Large),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
    ) {
        AppearanceSection("播放行为") {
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
        AppearanceSection("手势操控") {
            HoldSpeedSelector(appearance.holdSpeed, appearance::setHoldSpeed)
            SettingsDivider()
            MoyingSwitch(
                label = "左右侧双击快退 / 快进 10 秒",
                subtitle = "开启后画面中间双击仍为暂停/播放",
                checked = appearance.doubleTapSeekEnabled,
                onCheckedChange = appearance::setDoubleTapSeekEnabled,
            )
        }
        AppearanceSection("解码与内核") {
            SettingsNavigationRow(
                title = "播放内核",
                subtitle = "支持热切换并保留当前播放进度",
                value = appearance.playbackEngine.label,
                onClick = onOpenEngine,
            )
        }
    }
}

@Composable
private fun NetworkStorageTabBody(
    appearance: AppAppearanceState,
    scrollState: androidx.compose.foundation.ScrollState,
    cacheUsage: AppCacheUsage?,
    clearingCache: Boolean,
    clearNotice: String?,
    onClearCache: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(scrollState).padding(Theme.Space.Large),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
    ) {
        AppearanceSection("临时缓存") {
            val usage = cacheUsage
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
            ) {
                Column(Modifier.weight(Theme.Size.Weight), verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                    AppText("清理临时缓存", style = Theme.Type.Body)
                    AppText(
                        if (usage == null) "正在统计缓存占用…"
                        else "播放缓存 ${formatSize(usage.playbackBytes)} · 海报与临时 ${formatSize(usage.posterBytes + usage.tempBytes)}",
                        style = Theme.Type.NumericCaption,
                        color = Theme.Colors.Secondary,
                    )
                    AppText(
                        clearNotice ?: "自动限额 256 MB，不影响离线剧集、片源与观看记录",
                        style = Theme.Type.Caption,
                        color = if (clearNotice != null) Theme.Colors.Accent else Theme.Colors.Muted,
                    )
                }
                val canClear = !clearingCache && (usage == null || usage.clearableBytes > 0L)
                val clearTouch = rememberGlassTouchInteraction(enabled = canClear, tier = JellyPressTier.LIGHT)
                val reduced = LocalReducedMotion.current
                Box(
                    Modifier.heightIn(min = 38.dp)
                        .then(if (canClear) Modifier.observeGlassTouch(clearTouch, cancelOnDrag = true) else Modifier)
                        .then(if (canClear && !reduced) Modifier.liquidGlassJelly(clearTouch, tier = JellyPressTier.LIGHT) else Modifier)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(
                            if (canClear) Theme.Colors.Accent.copy(alpha = .16f)
                            else Theme.Colors.Muted.copy(alpha = .12f),
                        )
                        .hapticClickableWithTouch(enabled = canClear, touchOwner = clearTouch, onClick = onClearCache)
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
        AppearanceSection("在线播放") {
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
        AppearanceSection("离线下载") {
            DownloadConcurrencySelector(appearance.downloadConcurrency, appearance::setDownloadConcurrency)
        }
    }
}

@Composable
private fun StylePacksSubpage(appearance: AppAppearanceState) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Theme.Space.Large),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
    ) {
        StylePackGroups.forEach { group ->
            AppearanceSection(group.title) {
                Box(Modifier.fillMaxWidth().padding(Theme.Space.Medium)) {
                    StylePackChoices(group.packs, appearance.stylePack, appearance::setStylePack)
                }
            }
        }
    }
}

@Composable
private fun BackgroundSubpage(appearance: AppAppearanceState, onChooseImage: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Theme.Space.Large),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
    ) {
        AppearanceSection("背景样式") {
            BackgroundChoices(appearance.background, onSelect = { style ->
                if (style == AppBackgroundStyle.CUSTOM && appearance.customImageUri.isBlank()) onChooseImage()
                else appearance.setBackground(style)
            })
            if (appearance.background == AppBackgroundStyle.BUILT_IN || appearance.background == AppBackgroundStyle.CUSTOM) {
                SettingsDivider()
                WallpaperSoftnessSlider(appearance)
            }
        }
        AppearanceSection("内置壁纸") {
            Box(Modifier.fillMaxWidth().padding(top = Theme.Space.Medium)) {
                BuiltInWallpaperChoices(appearance.builtInWallpaper, appearance::setBuiltInWallpaper)
            }
        }
        AppearanceSection("自定义图片") {
            SettingsNavigationRow(
                title = if (appearance.customImageUri.isBlank()) "选择相册图片" else "更换背景图片",
                subtitle = if (appearance.customImageUri.isBlank()) "导入本机壁纸作为应用背景" else "已设置自定义背景，点击重新选择",
                value = if (appearance.customImageUri.isBlank()) null else "已选",
                onClick = onChooseImage,
            )
        }
    }
}

@Composable
private fun SkinSubpage(appearance: AppAppearanceState) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Theme.Space.Large),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
    ) {
        AppearanceSection("进度条与图标风格") {
            SliderAndIconSkinPanel(appearance)
        }
    }
}

@Composable
private fun PlaybackEngineSubpage(appearance: AppAppearanceState) {
    val appContext = LocalContext.current.applicationContext
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Theme.Space.Large),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
    ) {
        AppearanceSection("解码内核") {
            PlaybackEngineSelector(appearance.playbackEngine) { engine ->
                appearance.setPlaybackEngine(engine)
                PlaybackSession.get(appContext).controller.switchEngine(engine, persist = true)
            }
        }
        AppText(
            "切换后立即生效并保留当前集进度与画布；如个别旧片源出现音画不同步，可随时切回系统内核。",
            Modifier.padding(horizontal = Theme.Space.Small),
            style = Theme.Type.Caption,
            color = Theme.Colors.Secondary,
        )
    }
}

@Composable
private fun SettingsNavigationRow(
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
                    // 窄屏或大字号下将当前值放在标题下方优先保完整，避免左右互相挤压截断。
                    AppText(value, style = Theme.Type.Caption, color = Theme.Colors.Accent, maxLines = 2)
                } else {
                    AppText(subtitle, style = Theme.Type.Caption, color = Theme.Colors.Secondary, maxLines = 1)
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

private fun backgroundSummary(appearance: AppAppearanceState): String = when (appearance.background) {
    AppBackgroundStyle.BUILT_IN -> appearance.builtInWallpaper?.label ?: appearance.background.label
    AppBackgroundStyle.CUSTOM, AppBackgroundStyle.SOLID, AppBackgroundStyle.BLUE, AppBackgroundStyle.SAND ->
        appearance.background.label
}

@Composable
private fun SliderAndIconSkinPanel(appearance: AppAppearanceState) {
    val feedback = LocalInteractionHaptics.current
    var previewPos by remember { mutableLongStateOf(42_000L) }
    val previewDuration = 100_000L
    val activeSkin = appearance.effectiveSliderSkin
    Column(
        Modifier.fillMaxWidth().padding(Theme.Space.Large),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
    ) {
        // 实时试拖预览盒：选完皮肤可直接在这里拖动体验旋转樱花、动感猫耳、星尘或电音棱镜！
        val previewShape = RoundedCornerShape(18.dp)
        Column(
            Modifier.fillMaxWidth()
                .clip(previewShape)
                .background(Theme.Colors.Elevated.copy(alpha = if (Theme.isDark) 0.56f else 0.48f))
                .border(Theme.Space.Hairline, Theme.Glass.RimLight, previewShape)
                .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
            verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppText("实时试拖预览 · ${activeSkin.label}", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                Row(horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small), verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(Theme.IconPaths.Home, Modifier.size(16.dp), tint = Theme.Colors.Accent)
                    AppIcon(Theme.IconPaths.Search, Modifier.size(16.dp), tint = Theme.Colors.Text)
                    AppIcon(Theme.IconPaths.Bookmark, Modifier.size(16.dp), tint = Theme.Colors.Accent, filled = true)
                    AppIcon(Theme.IconPaths.Appearance, Modifier.size(16.dp), tint = Theme.Colors.Text)
                    AppIcon(Theme.IconPaths.Play, Modifier.size(16.dp), tint = Theme.Colors.Accent, filled = true)
                }
            }
            LiquidSlider(
                position = previewPos,
                duration = previewDuration,
                onSeek = { previewPos = it },
                bufferedPosition = 76_000L,
                contentLabel = "滑块皮肤预览",
                showTimeBubble = true,
                skin = activeSkin,
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
            AppText("进度条滑块皮肤", style = Theme.Type.Label, color = Theme.Colors.Secondary)
            val fontScale = LocalDensity.current.fontScale
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val columns = if (maxWidth >= 320.dp && fontScale <= 1.15f) 3 else 2
                val rows = SliderSkin.entries.chunked(columns)
                Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                    rows.forEach { rowItems ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                        ) {
                            rowItems.forEach { skin ->
                                val selected = appearance.sliderSkin == skin
                                val previewRenderSkin = if (skin == SliderSkin.FOLLOW_THEME) appearance.stylePack.defaultSliderSkin else skin
                                val chipShape = RoundedCornerShape(14.dp)
                                Row(
                                    Modifier.weight(1f)
                                        .heightIn(min = 42.dp)
                                        .clip(chipShape)
                                        .background(
                                            if (selected) Theme.Colors.AccentSurface
                                            else Theme.Colors.Elevated.copy(alpha = 0.55f),
                                        )
                                        .border(
                                            if (selected) 1.25.dp else Theme.Space.Hairline,
                                            if (selected) Theme.Colors.Accent else Theme.Colors.Border.copy(alpha = 0.65f),
                                            chipShape,
                                        )
                                        .hapticClickable(pressScale = false) {
                                            if (!selected) feedback.detent()
                                            appearance.setSliderSkin(skin)
                                        }
                                        .padding(horizontal = Theme.Space.Small),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                ) {
                                    if (previewRenderSkin != SliderSkin.LIQUID_GLASS) {
                                        val chipSprite = rememberSliderThumbSprite(previewRenderSkin)
                                        Canvas(Modifier.size(20.dp)) {
                                            drawAnimatedSliderThumb(
                                                skin = previewRenderSkin,
                                                center = Offset(size.width * 0.5f, size.height * 0.5f),
                                                baseRadius = size.minDimension * 0.36f,
                                                fraction = 0.25f,
                                                pressProgress = 0f,
                                                velocity = 0f,
                                                reducedMotion = true,
                                                sprite = chipSprite,
                                            )
                                        }
                                    }
                                    AppText(
                                        skin.label,
                                        style = Theme.Type.Caption,
                                        color = if (selected) Theme.Colors.Accent else Theme.Colors.Text,
                                        maxLines = 1,
                                    )
                                }
                            }
                            repeat(columns - rowItems.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
            AppText("全应用图标风格", style = Theme.Type.Label, color = Theme.Colors.Secondary)
            Row(
                Modifier.fillMaxWidth()
                    .clip(RoundedCornerShape(Theme.Radius.Pill))
                    .background(Theme.Colors.Elevated.copy(alpha = 0.68f))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                IconPack.entries.forEach { pack ->
                    val active = appearance.iconPack == pack
                    Box(
                        Modifier.weight(1f)
                            .heightIn(min = 38.dp)
                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                            .background(if (active) Theme.Colors.AccentSurface else Color.Transparent)
                            .hapticClickable(pressScale = false) {
                                if (!active) feedback.detent()
                                appearance.setIconPack(pack)
                            }
                            .padding(horizontal = Theme.Space.Small),
                        contentAlignment = Alignment.Center,
                    ) {
                        AppText(
                            pack.label,
                            style = Theme.Type.Caption,
                            color = if (active) Theme.Colors.Accent else Theme.Colors.Secondary,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WallpaperSoftnessSlider(appearance: AppAppearanceState) {
    var previewPercent by remember { mutableStateOf<Long?>(null) }
    val savedPercent = (appearance.wallpaperSoftness * 100f).roundToLong()
    val shown = previewPercent ?: savedPercent
    Column(Modifier.fillMaxWidth().padding(start = Theme.Space.Large, top = Theme.Space.Small, end = Theme.Space.Large, bottom = Theme.Space.XSmall)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                AppText("壁纸柔化与暗角", style = Theme.Type.Body)
                AppText("适当柔化可大幅提升文字与海报辨识度", style = Theme.Type.Micro, color = Theme.Colors.Muted)
            }
            AppText("$shown%", style = Theme.Type.Label, color = Theme.Colors.Accent)
        }
        LiquidSlider(
            position = savedPercent,
            duration = 100L,
            onSeek = { value ->
                appearance.setWallpaperSoftness(value / 100f)
                previewPercent = null
            },
            contentLabel = "壁纸柔化",
            describeValue = { "$it%" },
            onPreviewChange = { previewPercent = it },
        )
    }
}

@Composable
private fun DownloadConcurrencySelector(
    selected: DownloadConcurrencyMode,
    onSelect: (DownloadConcurrencyMode) -> Unit,
) {
    val feedback = LocalInteractionHaptics.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        AppText("离线并行加速（IDM 多分段 + HLS 并行）", style = Theme.Type.Body)
        AppText(selected.subtitle, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
        Row(
            Modifier.fillMaxWidth()
                .clip(RoundedCornerShape(Theme.Radius.Pill))
                .background(Theme.Colors.Elevated.copy(alpha = .7f))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            DownloadConcurrencyMode.entries.forEach { mode ->
                val active = selected == mode
                Box(
                    Modifier.weight(1f)
                        .heightIn(min = 36.dp)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(if (active) Theme.Colors.AccentSurface else Color.Transparent)
                        .hapticClickable(pressScale = false) {
                            if (!active) feedback.detent()
                            onSelect(mode)
                        }
                        .padding(horizontal = Theme.Space.Small),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText(
                        mode.label,
                        style = Theme.Type.Caption,
                        color = if (active) Theme.Colors.Accent else Theme.Colors.Secondary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaybackEngineSelector(selected: PlaybackEngine, onSelect: (PlaybackEngine) -> Unit) {
    val feedback = LocalInteractionHaptics.current
    Column(
        Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
        ) {
            Column(Modifier.weight(1f)) {
                AppText("播放内核", style = Theme.Type.Body)
                AppText(selected.subtitle, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
            }
            Row(
                Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                    .background(Theme.Colors.Elevated.copy(alpha = .7f))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                PlaybackEngine.entries.forEach { engine ->
                    val active = selected == engine
                    Box(
                        Modifier.heightIn(min = 34.dp)
                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                            .background(if (active) Theme.Colors.AccentSurface else Color.Transparent)
                            .hapticClickable(pressScale = false) {
                                if (!active) feedback.detent()
                                onSelect(engine)
                            }
                            .padding(horizontal = Theme.Space.Medium),
                        contentAlignment = Alignment.Center,
                    ) {
                        AppText(
                            engine.label,
                            style = Theme.Type.Label,
                            color = if (active) Theme.Colors.Accent else Theme.Colors.Secondary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HoldSpeedSelector(selected: Float, onSelect: (Float) -> Unit) {
    val feedback = LocalInteractionHaptics.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
    ) {
        Column(Modifier.weight(1f)) {
            AppText("长按画面临时倍速", style = Theme.Type.Body)
            AppText("部分设备 2× 音频兼容性更稳", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
        }
        Row(
            Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                .background(Theme.Colors.Elevated.copy(alpha = .7f))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Playback.HoldSpeedOptions.forEach { speed ->
                val active = selected == speed
                Box(
                    Modifier.heightIn(min = 34.dp).widthIn(min = 48.dp)
                        .clip(RoundedCornerShape(Theme.Radius.Pill))
                        .background(if (active) Theme.Colors.AccentSurface else Color.Transparent)
                        .hapticClickable(pressScale = false) {
                            if (!active) feedback.detent()
                            onSelect(speed)
                        }
                        .padding(horizontal = Theme.Space.Medium),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText("${speed.toInt()}×", style = Theme.Type.Label, color = if (active) Theme.Colors.Accent else Theme.Colors.Secondary)
                }
            }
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
private fun StylePackChoices(packs: List<AppStylePack>, selected: AppStylePack, onSelect: (AppStylePack) -> Unit) {
    AppearancePreviewGrid(packs, Modifier) { pack, previewHeight, modifier ->
        AppearancePreview(
            label = pack.label,
            asset = pack.wallpaperAsset,
            selected = selected == pack,
            previewHeight = previewHeight,
            modifier = modifier,
            swatch = Theme.previewSwatchFor(pack),
            timePreview = pack == AppStylePack.TIME,
            cinemaPreview = pack == AppStylePack.CINEMA,
        ) { onSelect(pack) }
    }
}

@Composable
private fun BuiltInWallpaperChoices(selected: BuiltInWallpaper?, onSelect: (BuiltInWallpaper) -> Unit) {
    AppearancePreviewGrid(
        BuiltInWallpaper.entries,
        Modifier.padding(start = Theme.Space.Medium, end = Theme.Space.Medium, bottom = Theme.Space.Medium),
    ) { wallpaper, previewHeight, modifier ->
        AppearancePreview(wallpaper.label, wallpaper.asset, selected == wallpaper, previewHeight, modifier) {
            onSelect(wallpaper)
        }
    }
}

@Composable
private fun <T> AppearancePreviewGrid(
    choices: List<T>,
    modifier: Modifier,
    preview: @Composable (T, Dp, Modifier) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth().selectableGroup()) {
        val textWidth = maxWidth / LocalDensity.current.fontScale.coerceAtLeast(1f)
        val columns = when {
            textWidth >= 340.dp -> 4
            textWidth >= 232.dp -> 3
            else -> 2
        }
        val spacing = Theme.Space.Small
        val previewWidth = (maxWidth - spacing * (columns - 1)) / columns
        val previewHeight = (previewWidth * 1.12f).coerceIn(76.dp, 108.dp)
        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium)) {
            for (row in choices.chunked(columns)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                    for (choice in row) preview(choice, previewHeight, Modifier.weight(1f))
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun AppearancePreview(
    label: String,
    asset: String?,
    selected: Boolean,
    previewHeight: Dp,
    modifier: Modifier,
    swatch: Theme.PackPreviewSwatch? = null,
    timePreview: Boolean = false,
    cinemaPreview: Boolean = false,
    onSelect: () -> Unit,
) {
    val feedback = LocalInteractionHaptics.current
    val shape = RoundedCornerShape(16.dp)
    val rimColor = if (selected) Theme.Colors.Accent else Theme.Glass.RimLight
    Column(
        modifier.selectable(selected, role = Role.RadioButton, interactionSource = null, indication = null) {
            if (!selected) feedback.detent()
            onSelect()
        },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Theme.Space.StatusGap),
    ) {
        Box(
            Modifier.fillMaxWidth().height(previewHeight)
                .clip(shape)
                .border(if (selected) 1.5.dp else Theme.Space.Hairline, rimColor, shape),
            contentAlignment = Alignment.Center,
        ) {
            if (cinemaPreview || timePreview) {
                val reduced = LocalReducedMotion.current
                var previewSeconds by remember(cinemaPreview, timePreview, reduced) { mutableFloatStateOf(0f) }
                LaunchedEffect(cinemaPreview, timePreview, reduced) {
                    if (reduced) return@LaunchedEffect
                    var start = 0L
                    var last = 0L
                    while (true) {
                        val now = withFrameNanos { it }
                        if (start == 0L) start = now
                        if (now - last >= 45_000_000L) {
                            last = now
                            previewSeconds = (now - start) / 1_000_000_000f
                        }
                    }
                }
                val motif = if (cinemaPreview) AmbientMotif.CINEMA_LIGHT else AmbientMotif.TIME_LIGHT
                val baseBg = if (cinemaPreview) Color(0xFF141126) else Color(0xFF1E2248)
                val previewAccent = if (cinemaPreview) Color(0xFFFF7A9E) else Color(0xFFF3B896)
                val previewSurface = if (cinemaPreview) Color(0xFF3E2960) else Color(0xFF6B5994)
                Canvas(Modifier.matchParentSize().background(baseBg)) {
                    drawDynamicLightBackdrop(motif, previewSeconds, isDark = true, accent = previewAccent, accentSurface = previewSurface)
                    drawAmbientMotifParticles(motif, previewSeconds, isDark = true, accent = previewAccent)
                }
                if (cinemaPreview) {
                    AppIcon(Theme.IconPaths.Play, Modifier.size(20.dp), tint = Color(0xFFF6E7D8), filled = true)
                }
            } else if (swatch != null) {
                // 双面微缩界面预览卡：左侧深色界面 + 右侧浅色界面 + 强调色胶囊与迎光玻璃反光。
                Row(Modifier.matchParentSize()) {
                    Column(
                        Modifier.weight(1f).fillMaxHeight().background(swatch.darkBg).padding(6.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Box(Modifier.fillMaxWidth(.8f).height(5.dp).clip(RoundedCornerShape(4.dp)).background(swatch.darkAccent))
                        Box(
                            Modifier.fillMaxWidth().weight(1f).padding(vertical = 5.dp)
                                .clip(RoundedCornerShape(6.dp)).background(swatch.darkCard),
                        )
                        Box(Modifier.fillMaxWidth(.65f).height(4.dp).clip(RoundedCornerShape(4.dp)).background(swatch.darkAccent.copy(alpha = .75f)))
                    }
                    Column(
                        Modifier.weight(1f).fillMaxHeight().background(swatch.lightBg).padding(6.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Box(Modifier.fillMaxWidth(.8f).height(5.dp).clip(RoundedCornerShape(4.dp)).background(swatch.lightAccent))
                        Box(
                            Modifier.fillMaxWidth().weight(1f).padding(vertical = 5.dp)
                                .clip(RoundedCornerShape(6.dp)).background(swatch.lightCard),
                        )
                        Box(Modifier.fillMaxWidth(.65f).height(4.dp).clip(RoundedCornerShape(4.dp)).background(swatch.lightAccent.copy(alpha = .75f)))
                    }
                }
                Box(
                    Modifier.matchParentSize().background(
                        Brush.linearGradient(
                            0f to Color.White.copy(alpha = .18f),
                            0.42f to Color.Transparent,
                            1f to Color.Black.copy(alpha = .12f),
                        ),
                    ),
                )
            } else if (asset == null) {
                Box(Modifier.matchParentSize().background(Brush.linearGradient(listOf(Color(0xFF252D3A), Color(0xFF0D1016)))))
                BrandIcon(Modifier.size(30.dp), forceOriginal = true)
            } else {
                AssetImage(asset, label, Modifier.matchParentSize().clearAndSetSemantics { })
            }
            if (selected) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(Theme.Space.XSmall).size(22.dp)
                        .background(Theme.Colors.Surface, RoundedCornerShape(Theme.Radius.Pill)),
                    contentAlignment = Alignment.Center,
                ) {
                    AppIcon(Theme.IconPaths.Check, Modifier.size(13.dp), tint = Theme.Colors.Accent)
                }
            }
        }
        AppText(label, style = Theme.Type.Caption.copy(textAlign = TextAlign.Center),
            color = if (selected) Theme.Colors.Accent else Theme.Colors.Text)
    }
}

@Composable
private fun ThemeSelector(selected: AppThemeMode, onSelect: (AppThemeMode) -> Unit) {
    val modes = AppThemeMode.entries
    val feedback = LocalInteractionHaptics.current
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup().padding(Theme.Space.XSmall)) {
        val tabWidth = maxWidth / modes.size
        val indicatorOffset = animateDpAsState(
            tabWidth * selected.ordinal, spring(dampingRatio = .86f, stiffness = 440f),
            label = "theme-selection",
        )
        Box(
            Modifier.matchParentSize(),
            contentAlignment = Alignment.CenterStart,
        ) {
            AmbientGlassSurface(
                modifier = Modifier.offset { IntOffset(indicatorOffset.value.roundToPx(), 0) }
                    .width(tabWidth).fillMaxHeight(),
                shape = RoundedCornerShape(Theme.Radius.Pill),
                tint = Theme.Colors.AccentSurface,
                lightResponse = false,
                style = CatalogGlassStyle.SCROLL,
            ) {
                Box(Modifier.fillMaxSize().background(Theme.Colors.AccentSurface.copy(alpha = .55f)))
            }
        }
        Row(Modifier.fillMaxWidth()) {
            for (mode in modes) {
                val active = mode == selected
                Box(
                    Modifier.weight(1f).heightIn(min = Theme.Appearance.OptionHeight)
                        .selectable(active, role = Role.RadioButton, interactionSource = null, indication = null) {
                            if (!active) feedback.detent()
                            onSelect(mode)
                        }.padding(horizontal = Theme.Space.XSmall, vertical = Theme.Space.Small),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText(mode.label, style = Theme.Type.Label, color = if (active) Theme.Colors.Accent else Theme.Colors.Text)
                }
            }
        }
    }
}

@Composable
private fun BackgroundChoices(selected: AppBackgroundStyle, onSelect: (AppBackgroundStyle) -> Unit) {
    val feedback = LocalInteractionHaptics.current
    Row(
        Modifier.fillMaxWidth().selectableGroup()
            .padding(horizontal = Theme.Space.Medium, vertical = Theme.Space.Medium),
        horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
    ) {
        for (style in AppBackgroundStyle.entries.filter { it != AppBackgroundStyle.BUILT_IN }) {
            val active = selected == style
            BackgroundSwatch(
                style, active,
                Modifier.weight(1f)
                    .selectable(active, role = Role.RadioButton, interactionSource = null, indication = null) {
                        if (!active) feedback.detent()
                        onSelect(style)
                    },
            )
        }
    }
}

@Composable
private fun BackgroundSwatch(style: AppBackgroundStyle, selected: Boolean, modifier: Modifier) {
    val colors = when (style) {
        AppBackgroundStyle.BLUE -> listOf(Theme.Appearance.PreviewBlueColor, Theme.Background.BlueBase)
        AppBackgroundStyle.SAND -> listOf(Theme.Appearance.PreviewSandColor, Theme.Background.SandBase)
        AppBackgroundStyle.CUSTOM -> listOf(Theme.Colors.AccentSurface, Theme.Colors.Elevated)
        else -> listOf(Theme.Colors.Elevated, Theme.Appearance.PreviewSolidColor)
    }
    Column(
        modifier, horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Theme.Space.StatusGap),
    ) {
        Box(
            Modifier.fillMaxWidth().height(Theme.Appearance.BackgroundPreviewHeight)
                .clip(RoundedCornerShape(14.dp)).background(Brush.linearGradient(colors)),
            contentAlignment = Alignment.Center,
        ) {
            when {
                selected -> Box(
                    Modifier.size(25.dp).background(Theme.Colors.AccentSurface, RoundedCornerShape(Theme.Radius.Pill)),
                    contentAlignment = Alignment.Center,
                ) {
                    AppIcon(Theme.IconPaths.Check, Modifier.size(16.dp), tint = Theme.Colors.Accent)
                }
                style == AppBackgroundStyle.CUSTOM -> AppText("＋", style = Theme.Type.Section, color = Theme.Colors.Secondary)
            }
        }
        AppText(style.label, style = Theme.Type.Caption, color = if (selected) Theme.Colors.Accent else Theme.Colors.Secondary)
    }
}

@Composable
internal fun SettingsDivider() {
    Spacer(Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Large).height(Theme.Space.Hairline)
        .background(Theme.Colors.Border.copy(alpha = .55f)))
}
