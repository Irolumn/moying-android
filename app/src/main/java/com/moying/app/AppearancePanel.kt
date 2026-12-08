package com.moying.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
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

/** 统一的外观与播放体验设置面板：分组主题套装、壁纸柔化、液态玻璃、播放习惯与防误触恢复默认。 */
@Composable
fun AppearancePanelContent(
    appearance: AppAppearanceState,
    message: String? = null,
    onDismiss: () -> Unit,
    onChooseImage: () -> Unit,
    onReset: () -> Unit,
    ready: Boolean = true,
) {
    var showGlassSettings by rememberSaveable { mutableStateOf(false) }
    var showBuiltInWallpapers by rememberSaveable { mutableStateOf(false) }
    var confirmReset by remember { mutableStateOf(false) }
    val appearanceScroll = rememberScrollState()
    BackHandler(enabled = ready && showGlassSettings) { showGlassSettings = false }

    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(start = Theme.Space.Page, end = Theme.Space.Medium, top = Theme.Space.Medium),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (showGlassSettings) {
                IconAction("返回设置", Theme.IconPaths.Back, { showGlassSettings = false })
            }
            AppText(
                if (showGlassSettings) "液态玻璃设置" else "外观与设置",
                style = Theme.Type.PageTitle, modifier = Modifier.weight(1f),
            )
            AmbientGlassSurface(
                shape = RoundedCornerShape(Theme.Radius.Pill),
                style = CatalogGlassStyle.SCROLL,
                pressDeformation = true,
            ) {
                IconAction("关闭设置", Theme.IconPaths.Close, onDismiss)
            }
        }
        if (showGlassSettings) {
            GlassSettingsContent(appearance)
            return@Column
        }

        Column(
            Modifier.fillMaxWidth().verticalScroll(appearanceScroll).padding(Theme.Space.Large),
            verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
        ) {
            AppearanceSection("主题套装") {
                Column(
                    Modifier.fillMaxWidth().padding(Theme.Space.Medium),
                    verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
                ) {
                    StylePackGroups.forEach { group ->
                        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                            AppText(group.title, style = Theme.Type.Micro, color = Theme.Colors.Muted, modifier = Modifier.padding(start = Theme.Space.XSmall))
                            StylePackChoices(group.packs, appearance.stylePack, appearance::setStylePack)
                        }
                    }
                }
            }
            AppearanceSection("滑块与图标皮肤") {
                SliderAndIconSkinPanel(appearance)
            }
            AppearanceSection("显示模式") {
                ThemeSelector(appearance.themeMode, appearance::setThemeMode)
            }
            AppearanceSection("背景") {
                BackgroundChoices(appearance.background, onSelect = { style ->
                    if (style == AppBackgroundStyle.CUSTOM && appearance.customImageUri.isBlank()) onChooseImage()
                    else appearance.setBackground(style)
                })
                if (appearance.background == AppBackgroundStyle.BUILT_IN || appearance.background == AppBackgroundStyle.CUSTOM) {
                    SettingsDivider()
                    WallpaperSoftnessSlider(appearance)
                }
                SettingsDivider()
                Row(
                    Modifier.fillMaxWidth().heightIn(min = Theme.Size.Touch)
                        .hapticClickable { showBuiltInWallpapers = !showBuiltInWallpapers }
                        .semantics { stateDescription = if (showBuiltInWallpapers) "已展开" else "已收起" }
                        .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                ) {
                    AppText("内置壁纸", style = Theme.Type.Body, modifier = Modifier.weight(1f))
                    appearance.builtInWallpaper?.let {
                        AppText(it.label, style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                    }
                    AppIcon(Theme.IconPaths.Chevron, Modifier.size(16.dp).rotate(if (showBuiltInWallpapers) -90f else 90f),
                        tint = Theme.Colors.Secondary)
                }
                if (showBuiltInWallpapers) {
                    BuiltInWallpaperChoices(appearance.builtInWallpaper, appearance::setBuiltInWallpaper)
                }
                SettingsDivider()
                Row(
                    Modifier.fillMaxWidth().heightIn(min = Theme.Size.Touch).hapticClickable(onClick = onChooseImage)
                        .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AppText(
                        if (appearance.customImageUri.isBlank()) "选择背景图片" else "更换背景图片",
                        style = Theme.Type.Body, modifier = Modifier.weight(1f),
                    )
                    AppIcon(Theme.IconPaths.Chevron, Modifier.size(16.dp), tint = Theme.Colors.Secondary)
                }
            }
            AppearanceSection("液态玻璃") {
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 68.dp)
                        .hapticClickable { showGlassSettings = true }
                        .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Large),
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        AppText("材质预设与光学微调", style = Theme.Type.Body)
                        AppText("场景预设、底栏折射与分区参数", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
                    }
                    AppIcon(Theme.IconPaths.Chevron, Modifier.size(16.dp), tint = Theme.Colors.Secondary)
                }
            }
            AppearanceSection("播放与习惯") {
                val appContext = LocalContext.current
                PlaybackEngineSelector(appearance.playbackEngine) { engine ->
                    appearance.setPlaybackEngine(engine)
                    PlaybackSession.get(appContext).controller.switchEngine(engine, persist = true)
                }
                SettingsDivider()
                MoyingSwitch(
                    label = "播完自动连播下一集",
                    subtitle = "剧集播完或跳过片尾时倒计时切至下一集",
                    checked = appearance.autoPlayNext,
                    onCheckedChange = appearance::setAutoPlayNext,
                )
                SettingsDivider()
                HoldSpeedSelector(appearance.holdSpeed, appearance::setHoldSpeed)
                SettingsDivider()
                MoyingSwitch(
                    label = "切回桌面自动小窗",
                    subtitle = "关闭时切回桌面仅暂停播放；开启后播放中切回桌面自动打开小窗",
                    checked = appearance.autoPipOnLeave,
                    onCheckedChange = appearance::setAutoPipOnLeave,
                )
                SettingsDivider()
                MoyingSwitch(
                    label = "左右侧双击快退 / 快进 10 秒",
                    subtitle = "开启后画面中间双击仍为暂停/播放",
                    checked = appearance.doubleTapSeekEnabled,
                    onCheckedChange = appearance::setDoubleTapSeekEnabled,
                )
                SettingsDivider()
                MoyingSwitch(
                    label = "仅 Wi-Fi 预缓存",
                    subtitle = "移动数据下仅按当前播放进度缓存",
                    checked = appearance.wifiOnlyPrecache,
                    onCheckedChange = appearance::setWifiOnlyPrecache,
                )
                SettingsDivider()
                MoyingSwitch(
                    label = "多路并行缓冲",
                    subtitle = "Wi-Fi 播放时 6 路并发预缓冲 HLS 分片与 MP4 分块，减少卡顿与拖进度等待",
                    checked = appearance.multiStreamBuffer,
                    onCheckedChange = appearance::setMultiStreamBuffer,
                )
                SettingsDivider()
                DownloadConcurrencySelector(appearance.downloadConcurrency, appearance::setDownloadConcurrency)
                SettingsDivider()
                MoyingSwitch(
                    label = "下一集预取",
                    subtitle = "Wi-Fi 且当前集缓冲充足时预加载下一集",
                    checked = appearance.nextEpisodePrefetch,
                    onCheckedChange = appearance::setNextEpisodePrefetch,
                )
            }
            AppearanceSection("存储与缓存") {
                val appContext = LocalContext.current.applicationContext
                val scope = rememberCoroutineScope()
                var cacheUsage by remember { mutableStateOf<AppCacheUsage?>(null) }
                var clearingCache by remember { mutableStateOf(false) }
                var clearNotice by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(appContext) {
                    cacheUsage = withContext(Dispatchers.IO) { AppStorageCleaner.measure(appContext) }
                }
                val usage = cacheUsage
                Row(
                    Modifier.fillMaxWidth().padding(vertical = Theme.Space.Small),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
                ) {
                    Column(Modifier.weight(Theme.Size.Weight), verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
                        AppText("临时播放与海报缓存", style = Theme.Type.Label)
                        AppText(
                            if (usage == null) "正在统计缓存占用…"
                            else "播放 ${formatSize(usage.playbackBytes)} · 海报与临时 ${formatSize(usage.posterBytes + usage.tempBytes)}（上限 256 MB）",
                            style = Theme.Type.NumericCaption,
                            color = Theme.Colors.Secondary,
                        )
                        AppText(
                            clearNotice ?: "位于系统缓存目录，不影响离线下载、片源与观看记录",
                            style = Theme.Type.Caption,
                            color = if (clearNotice != null) Theme.Colors.Accent else Theme.Colors.Muted,
                        )
                    }
                    val canClear = !clearingCache && (usage == null || usage.clearableBytes > 0L)
                    Box(
                        Modifier.heightIn(min = 38.dp)
                            .clip(RoundedCornerShape(Theme.Radius.Pill))
                            .background(
                                if (canClear) Theme.Colors.Accent.copy(alpha = .16f)
                                else Theme.Colors.Muted.copy(alpha = .12f),
                            )
                            .hapticClickable(enabled = canClear) {
                                clearingCache = true
                                clearNotice = null
                                scope.launch {
                                    val freed = withContext(Dispatchers.IO) {
                                        AppStorageCleaner.clearTemporaryCaches(appContext)
                                    }
                                    cacheUsage = withContext(Dispatchers.IO) { AppStorageCleaner.measure(appContext) }
                                    OfflineCacheManager.get(appContext).refreshAvailableSpace()
                                    clearNotice = if (freed > 0L) "已释放 ${formatSize(freed)} 临时缓存" else "当前已无待清理缓存"
                                    clearingCache = false
                                }
                            }
                            .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.XSmall),
                        contentAlignment = Alignment.Center,
                    ) {
                        AppText(
                            when {
                                clearingCache -> "清理中"
                                usage != null && usage.clearableBytes == 0L -> "已清理"
                                else -> "清理缓存"
                            },
                            style = Theme.Type.Label,
                            color = if (canClear) Theme.Colors.Accent else Theme.Colors.Muted,
                        )
                    }
                }
            }
            message?.let { AppText(it, style = Theme.Type.Caption, color = Theme.Colors.Accent) }
            AmbientGlassSurface(
                Modifier.align(Alignment.End), shape = RoundedCornerShape(Theme.Radius.Pill),
                style = CatalogGlassStyle.SCROLL,
                pressDeformation = true,
            ) {
                Box(
                    Modifier.heightIn(min = Theme.Size.Touch).hapticClickable { confirmReset = true }
                        .padding(horizontal = Theme.Space.Large),
                    contentAlignment = Alignment.Center,
                ) {
                    AppText("恢复默认外观", style = Theme.Type.Label, color = Theme.Colors.Secondary)
                }
            }
        }
    }

    if (confirmReset) {
        GlassConfirmDialog(
            title = "恢复默认外观？",
            body = "将重置深浅模式、主题套装、自选壁纸及所有液态玻璃微调参数为默认状态。观看历史、收藏、片源与播放习惯不受影响。",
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
                .background(Theme.Colors.Elevated.copy(alpha = if (Theme.isDark) 0.56f else 0.72f))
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
            val rows = SliderSkin.entries.chunked(3)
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
                                    .hapticClickable {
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
                        repeat(3 - rowItems.size) { Spacer(Modifier.weight(1f)) }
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
                            .hapticClickable {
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
                        .hapticClickable {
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
                            .hapticClickable {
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
                        .hapticClickable {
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
