package com.moying.app

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToLong

@Composable
internal fun SliderAndIconSkinPanel(appearance: AppAppearanceState) {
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
internal fun WallpaperSoftnessSlider(appearance: AppAppearanceState) {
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
internal fun DownloadConcurrencySelector(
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
internal fun PlaybackEngineSelector(selected: PlaybackEngine, onSelect: (PlaybackEngine) -> Unit) {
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
internal fun HoldSpeedSelector(selected: Float, onSelect: (Float) -> Unit) {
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

private data class PreviewColors(val background: Color, val accent: Color, val surface: Color)

private val dynamicPreviewColors = mapOf(
    AmbientMotif.CINEMA_LIGHT to PreviewColors(Color(0xFF141126), Color(0xFFFF7A9E), Color(0xFF3E2960)),
    AmbientMotif.TIME_LIGHT to PreviewColors(Color(0xFF1E2248), Color(0xFFF3B896), Color(0xFF6B5994)),
    AmbientMotif.FILM_GRAIN_LIGHT to PreviewColors(Color(0xFF14110F), Color(0xFFF2A65A), Color(0xFF452C1B)),
    AmbientMotif.AURORA_RIBBON to PreviewColors(Color(0xFF071119), Color(0xFF4AF2A1), Color(0xFF123E38)),
)

@Composable
internal fun StylePackChoices(packs: List<AppStylePack>, selected: AppStylePack, onSelect: (AppStylePack) -> Unit) {
    AppearancePreviewGrid(packs, Modifier) { pack, previewHeight, modifier ->
        AppearancePreview(
            label = pack.label,
            asset = pack.wallpaperAsset,
            selected = selected == pack,
            previewHeight = previewHeight,
            modifier = modifier,
            swatch = Theme.previewSwatchFor(pack),
            dynamicMotif = pack.ambientMotif.takeIf { it in dynamicPreviewColors },
            showPlayBadge = pack == AppStylePack.CINEMA,
        ) { onSelect(pack) }
    }
}

@Composable
internal fun BuiltInWallpaperChoices(selected: BuiltInWallpaper?, onSelect: (BuiltInWallpaper) -> Unit) {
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
    dynamicMotif: AmbientMotif? = null,
    showPlayBadge: Boolean = false,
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
            if (dynamicMotif != null) {
                val reduced = LocalReducedMotion.current
                var previewSeconds by remember(dynamicMotif, reduced) { mutableFloatStateOf(0f) }
                LaunchedEffect(dynamicMotif, reduced) {
                    if (reduced) return@LaunchedEffect
                    var start = 0L
                    var last = 0L
                    while (true) {
                        val now = withFrameNanos { it }
                        if (start == 0L) start = now
                        if (now - last >= 33_000_000L) {
                            last = now
                            previewSeconds = (now - start) / 1_000_000_000f
                        }
                    }
                }
                val (baseBg, previewAccent, previewSurface) = dynamicPreviewColors.getValue(dynamicMotif)
                Canvas(Modifier.matchParentSize().background(baseBg)) {
                    drawDynamicLightBackdrop(dynamicMotif, previewSeconds, isDark = true, accent = previewAccent, accentSurface = previewSurface)
                    drawAmbientMotifParticles(dynamicMotif, previewSeconds, isDark = true, accent = previewAccent)
                }
                if (showPlayBadge) {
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
internal fun ThemeSelector(selected: AppThemeMode, onSelect: (AppThemeMode) -> Unit) {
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
                style = CatalogGlassStyle.OSHIN_CONTROL,
            ) {
                Box(Modifier.fillMaxSize().background(Theme.Colors.AccentSurface.copy(alpha = if (Theme.isDark) 0.22f else 0.28f)))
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
internal fun BackgroundChoices(selected: AppBackgroundStyle, onSelect: (AppBackgroundStyle) -> Unit) {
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
