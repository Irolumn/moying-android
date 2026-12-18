package com.moying.app

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlin.math.roundToLong

private const val Percent = 100L

private data class GlassPresetOption(val label: String, val tuning: GlassTuning)

internal fun glassMatchesPreset(actual: GlassTuning, target: GlassTuning): Boolean =
    kotlin.math.abs(actual.transparency - target.transparency) < 0.025f &&
        kotlin.math.abs(actual.blur - target.blur) < 0.025f &&
        kotlin.math.abs(actual.refraction - target.refraction) < 0.025f &&
        kotlin.math.abs(actual.highlight - target.highlight) < 0.025f &&
        kotlin.math.abs(actual.saturation - target.saturation) < 0.035f

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GlassSettingsContent(appearance: AppAppearanceState) {
    var area by rememberSaveable { mutableStateOf<GlassArea?>(null) }
    var compareOriginal by rememberSaveable { mutableStateOf(false) }
    var previewHighContrast by rememberSaveable { mutableStateOf(false) }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    // 收起高级微调时保留当前调节范围，不再静默切回全局。
    val current = area
    val saved = appearance.glassTuningState(current)
    val draft = remember(current) { mutableStateOf<GlassTuning?>(null) }
    val lightDraft = remember { mutableStateOf<Long?>(null) }
    val liveLight = LocalGlassLight.current
    val previewLight = remember(appearance, liveLight) {
        derivedStateOf {
            val angle = lightDraft.value
            if (angle != null && (!appearance.glassFollowsTilt || appearance.glassFeatures.lowPower)) {
                glassLightDirection(angle.toFloat())
            } else liveLight.value
        }
    }
    val custom = current != null && appearance.hasGlassOverride(current)
    val previewAreas = remember(current) { current?.let(::listOf) ?: GlassArea.entries }
    val preview = remember(appearance, current, draft) {
        previewAreas.associateWith { sample ->
            derivedStateOf {
                when {
                    sample == current -> draft.value ?: saved.value
                    current == null && !appearance.hasGlassOverride(sample) -> sample.inheritedTuning(draft.value ?: saved.value)
                    else -> appearance.glassTuningState(sample).value
                }
            }
        }
    }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Theme.Space.Large),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Medium),
    ) {
        val feedback = LocalInteractionHaptics.current
        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.XSmall)) {
            Row(
                Modifier.fillMaxWidth().padding(start = Theme.Space.Small),
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AppText(
                    if (compareOriginal) "原始背景" else if (previewHighContrast) "高反差预览" else "主题真景预览",
                    style = Theme.Type.Label,
                    color = Theme.Colors.Secondary,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                )
                GlassTextButton(if (previewHighContrast) "主题真景" else "高反差图") {
                    feedback.detent()
                    previewHighContrast = !previewHighContrast
                }
                GlassTextButton(if (compareOriginal) "显示玻璃" else "对比原图") {
                    feedback.detent()
                    compareOriginal = !compareOriginal
                }
            }
            GlassPreview(
                appearance = appearance,
                tuning = preview,
                original = compareOriginal,
                highContrastTest = previewHighContrast,
                navGlass = appearance.navigationGlassEnabled,
                light = previewLight,
            )
        }

        GlassQualitySection(appearance)

        // 前置直觉场景预设，实时高亮命中档位；手工偏离预设时显示「自定义」标签。
        val activeTuning = draft.value ?: saved.value
        val presets = remember(current) {
            listOf(
                GlassPresetOption("清透", GlassTuning(transparency = .91f, blur = .08f, refraction = .76f, highlight = .36f)),
                GlassPresetOption("均衡", current?.inheritedTuning(GlassTuning.Default) ?: GlassTuning.Default),
                GlassPresetOption("柔雾", GlassTuning(transparency = .45f, blur = .65f, refraction = .34f, highlight = .28f, saturation = .40f)),
                GlassPresetOption("高对比", GlassTuning(transparency = .24f, blur = .78f, refraction = .12f, highlight = .18f, saturation = .32f)),
            )
        }
        val anyPresetMatched = presets.any { glassMatchesPreset(activeTuning, it.tuning) }
        Column(verticalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Small),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
            ) {
                AppText(
                    if (current == null) "全局预设" else "${current.label}预设",
                    style = Theme.Type.Label,
                    color = Theme.Colors.Secondary,
                    modifier = Modifier.weight(1f),
                )
                if (!anyPresetMatched) {
                    Box(
                        Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                            .background(Theme.Colors.AccentSurface)
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        AppText("自定义", style = Theme.Type.Micro, color = Theme.Colors.Accent)
                    }
                }
                if (current != null && !showAdvanced) {
                    AppText(
                        "切回全局",
                        style = Theme.Type.Caption,
                        color = Theme.Colors.Accent,
                        modifier = Modifier.clip(RoundedCornerShape(Theme.Radius.Pill))
                            .hapticClickable {
                                feedback.detent()
                                area = null
                            }
                            .padding(horizontal = Theme.Space.Small, vertical = 4.dp),
                    )
                }
            }
            AppearanceSection {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = Theme.Space.Small, vertical = Theme.Space.XSmall),
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.XSmall),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    presets.forEach { preset ->
                        val matched = glassMatchesPreset(activeTuning, preset.tuning)
                        SettingsTextButton(
                            label = preset.label,
                            selected = matched,
                            modifier = Modifier.weight(1f),
                        ) {
                            feedback.detent()
                            draft.value = null
                            appearance.setGlassTuning(preset.tuning, current)
                        }
                    }
                }
            }
        }

        AppearanceSection {
            MoyingSwitch(
                label = "底部导航栏玻璃折射",
                subtitle = "关闭可省电并使用柔和半透明底栏",
                checked = appearance.navigationGlassEnabled,
                onCheckedChange = appearance::setNavigationGlassEnabled,
            )
            SettingsDivider()
            Row(
                Modifier.fillMaxWidth().heightIn(min = Theme.Size.Touch)
                    .hapticClickable(pressScale = false) { showAdvanced = !showAdvanced }
                    .semantics { stateDescription = if (showAdvanced) "已展开" else "已收起" }
                    .padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Medium),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
            ) {
                Column(Modifier.weight(1f)) {
                    AppText("高级参数微调", style = Theme.Type.Body)
                    AppText(
                        if (current != null) "当前作用域：${current.label} · 按区域调整通透度、模糊与光源"
                        else "按区域单独调整通透度、模糊、折射与光源",
                        style = Theme.Type.Caption,
                        color = Theme.Colors.Secondary,
                    )
                }
                AppIcon(Theme.IconPaths.Chevron, Modifier.size(16.dp).rotate(if (showAdvanced) -90f else 90f), tint = Theme.Colors.Secondary)
            }
        }

        if (showAdvanced) {
            AppearanceSection("调节范围") {
                val pill = RoundedCornerShape(Theme.Radius.Pill)
                val allAreas = remember { listOf<GlassArea?>(null) + GlassArea.entries }
                FlowRow(
                    Modifier.fillMaxWidth().selectableGroup().padding(Theme.Space.Medium),
                    horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                    verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
                ) {
                    allAreas.forEach { option ->
                        val selected = option == area
                        val overridden = option != null && appearance.hasGlassOverride(option)
                        Row(
                            Modifier.heightIn(min = 42.dp)
                                .clip(pill)
                                .background(
                                    if (selected) Theme.Colors.AccentSurface
                                    else Theme.Colors.Elevated.copy(alpha = if (Theme.isDark) 0.42f else 0.56f),
                                )
                                .border(
                                    if (selected) 1.2.dp else Theme.Space.Hairline,
                                    if (selected) Theme.Colors.Accent else Theme.Colors.Border.copy(alpha = 0.55f),
                                    pill,
                                )
                                .selectable(
                                    selected = selected,
                                    role = Role.RadioButton,
                                    interactionSource = null,
                                    indication = null,
                                ) {
                                    if (!selected) feedback.detent()
                                    area = option
                                    compareOriginal = false
                                }
                                .padding(horizontal = Theme.Space.Medium),
                            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AppText(
                                option?.label ?: "全局",
                                style = Theme.Type.Caption,
                                maxLines = 1,
                                color = if (selected) Theme.Colors.Accent else Theme.Colors.Text,
                            )
                            if (overridden) {
                                Box(
                                    Modifier.size(6.dp)
                                        .clip(pill)
                                        .background(Theme.Colors.Accent),
                                )
                            }
                        }
                    }
                }
            }
            AppText(
                when {
                    current == null -> "统一调整跟随全局的区域 · 海报模糊单独调节"
                    custom -> "独立参数 · 全局调整不影响这里"
                    current == GlassArea.POSTER -> "模糊默认为 0% · 其他参数跟随全局"
                    else -> "跟随全局 · 调整任一参数后独立"
                },
                Modifier.padding(horizontal = Theme.Space.Small),
                style = Theme.Type.Caption, color = Theme.Colors.Secondary,
            )
            AppearanceSection("材质") {
                GlassTuningSlider("通透度", current, appearance, saved, draft, GlassTuning::transparency) { copy(transparency = it) }
                SettingsDivider()
                GlassTuningSlider("模糊", current, appearance, saved, draft, GlassTuning::blur) { copy(blur = it) }
                SettingsDivider()
                GlassTuningSlider("折射", current, appearance, saved, draft, GlassTuning::refraction) { copy(refraction = it) }
                SettingsDivider()
                GlassTuningSlider("边缘高光", current, appearance, saved, draft, GlassTuning::highlight) { copy(highlight = it) }
                SettingsDivider()
                GlassTuningSlider("背景饱和度", current, appearance, saved, draft, GlassTuning::saturation) { copy(saturation = it) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) AppearanceSection("光源") {
                val lowPowerLocked = appearance.glassFeatures.lowPower
                MoyingSwitch(
                    label = "高光跟随手机倾斜",
                    subtitle = if (lowPowerLocked) "流畅性能模式已开启，已自动锁定固定光源以省电" else "应用于所有区域",
                    checked = appearance.glassFollowsTilt && !lowPowerLocked,
                    enabled = !lowPowerLocked,
                    onCheckedChange = {
                        lightDraft.value = null
                        appearance.setGlassFollowsTilt(it)
                    },
                )
                if (!appearance.glassFollowsTilt || lowPowerLocked) {
                    SettingsDivider()
                    GlassLightAngleSlider(appearance, lightDraft)
                }
            }
            if (current == null && GlassArea.entries.any(appearance::hasGlassOverride)) {
                Box(Modifier.align(Alignment.End)) {
                    GlassTextButton("所有区域跟随全局") {
                        draft.value = null
                        appearance.clearGlassOverrides()
                    }
                }
            }
            if (current == null || custom) {
                Box(Modifier.align(Alignment.End)) {
                    GlassTextButton(if (current == null) "恢复全局默认" else "恢复跟随全局") {
                        draft.value = null
                        if (current == null) {
                            lightDraft.value = null
                            appearance.resetGlobalGlassTuning()
                        } else appearance.followGlobalGlass(current)
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassQualitySection(appearance: AppAppearanceState) {
    val quality = appearance.glassQuality
    val capable = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    AppearanceSection("玻璃画质") {
        Box(Modifier.fillMaxWidth().padding(Theme.Space.Small)) {
            MoyingSegmentedControl(
                options = GlassQuality.entries,
                selected = quality,
                labelOf = { it.label },
                onSelect = appearance::chooseGlassQuality,
            )
        }
        if (!capable || quality != GlassQuality.CUSTOM) {
            AppText(when {
                !capable -> "当前系统使用轻量玻璃，文字折射与按钮融合需要 Android 13 或更高版本"
                quality == GlassQuality.STANDARD -> "简化阴影和海报采样，保留滑块动效与触摸高光"
                else -> "滑块抬起时折射文字，按住首页按钮时相邻玻璃自然相连"
            }, style = Theme.Type.Caption, color = Theme.Colors.Secondary,
                modifier = Modifier.padding(horizontal = Theme.Space.Large, vertical = Theme.Space.Small))
        }
        if (quality == GlassQuality.CUSTOM) {
            val options = appearance.customGlass
            fun update(change: GlassFeatures.() -> GlassFeatures) = appearance.saveCustomGlass(appearance.customGlass.change())
            if (capable) {
                MoyingSwitch(label = "文字透镜", subtitle = "在玻璃底栏和片库滑块内放大并折射内容",
                    checked = options.textLens, onCheckedChange = { update { copy(textLens = it) } })
                MoyingSwitch(label = "按钮融合", subtitle = "按压时连接首页顶部相邻按钮",
                    checked = options.joinButtons, onCheckedChange = { update { copy(joinButtons = it) } })
            }
            MoyingSwitch(label = "高光扩散", subtitle = "松手后从触点向外淡出",
                checked = options.spreadingLight, onCheckedChange = { update { copy(spreadingLight = it) } })
            MoyingSwitch(label = "流畅性能模式", subtitle = "减少离屏阴影与海报单卡玻璃采样",
                checked = options.lowPower, onCheckedChange = { update { copy(lowPower = it) } })
        }
    }
}

@Composable
private fun GlassTextButton(label: String, onClick: () -> Unit) {
    AmbientGlassSurface(
        shape = RoundedCornerShape(Theme.Radius.Pill),
        style = CatalogGlassStyle.SCROLL,
        pressDeformation = true,
        pressTier = JellyPressTier.LIGHT,
    ) {
        SettingsTextButton(label, jelly = false, onClick = onClick)
    }
}

@Composable
private fun SettingsTextButton(
    label: String,
    jelly: Boolean = true,
    selected: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val pill = RoundedCornerShape(Theme.Radius.Pill)
    val base = modifier.heightIn(min = Theme.Size.Touch)
        .clip(pill)
        .background(if (selected) Theme.Colors.AccentSurface else Color.Transparent)
        .then(if (selected) Modifier.border(1.2.dp, Theme.Colors.Accent.copy(alpha = 0.7f), pill) else Modifier)
    val interactive = if (jelly) {
        base.dampedJellyClickable(tier = JellyPressTier.LIGHT, shape = pill, onClick = onClick)
    } else {
        base.hapticClickable(pressScale = false, onClick = onClick)
    }
    Box(
        interactive.padding(horizontal = Theme.Space.Small),
        contentAlignment = Alignment.Center,
    ) {
        AppText(
            label,
            style = if (selected) Theme.Type.Label else Theme.Type.Caption,
            color = if (selected) Theme.Colors.Accent else Theme.Colors.Text,
            maxLines = 1,
        )
    }
}

@Composable
private fun GlassTuningSlider(
    label: String,
    area: GlassArea?,
    appearance: AppAppearanceState,
    saved: State<GlassTuning>,
    draft: MutableState<GlassTuning?>,
    select: (GlassTuning) -> Float,
    update: GlassTuning.(Float) -> GlassTuning,
) {
    val valueState = remember(saved, draft, select) {
        derivedStateOf { (select(draft.value ?: saved.value) * Percent).roundToLong() }
    }
    Column(Modifier.fillMaxWidth().padding(start = Theme.Space.Large, top = Theme.Space.Small, end = Theme.Space.Large)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            AppText(label, style = Theme.Type.Body)
            AppText("${valueState.value}%", style = Theme.Type.Label, color = Theme.Colors.Accent)
        }
        LiquidSlider(
            position = (select(saved.value) * Percent).roundToLong(),
            duration = Percent,
            onSeek = { value ->
                appearance.setGlassTuning(saved.value.update(value.toFloat() / Percent), area)
                draft.value = null
            },
            contentLabel = label,
            describeValue = { "$it%" },
            onPreviewChange = { value ->
                draft.value = value?.let { saved.value.update(it.toFloat() / Percent) }
            },
        )
    }
}

@Composable
private fun GlassLightAngleSlider(appearance: AppAppearanceState, draft: MutableState<Long?>) {
    val saved = appearance.glassLightAngle.roundToLong()
    val label = "固定高光角度"
    Column(Modifier.fillMaxWidth().padding(start = Theme.Space.Large, top = Theme.Space.Small, end = Theme.Space.Large)) {
        GlassLightAngleReadout(label, saved, draft)
        LiquidSlider(
            position = saved,
            duration = MaxGlassLightAngle,
            onSeek = {
                appearance.setGlassLightAngle(it.toFloat())
                draft.value = null
            },
            contentLabel = label,
            describeValue = { "$it°" },
            onPreviewChange = { draft.value = it },
        )
    }
}

@Composable
private fun GlassLightAngleReadout(label: String, saved: Long, draft: State<Long?>) {
    val value = draft.value ?: saved
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        AppText(label, style = Theme.Type.Body)
        AppText("$value°", style = Theme.Type.Label, color = Theme.Colors.Accent)
    }
}

@Composable
private fun GlassPreview(
    appearance: AppAppearanceState,
    tuning: Map<GlassArea, State<GlassTuning>>,
    original: Boolean,
    highContrastTest: Boolean,
    navGlass: Boolean,
    light: State<Offset>,
) {
    val backdrop = rememberAmbientBackdrop()
    val shape = RoundedCornerShape(Theme.Radius.Card)
    val dark = Theme.isDark
    val useRealBackdrop = !highContrastTest &&
        (appearance.background != AppBackgroundStyle.SOLID || appearance.stylePack.ambientMotif != AmbientMotif.NONE)

    Box(Modifier.fillMaxWidth().height(148.dp).clip(shape)
        .clearAndSetSemantics { contentDescription = if (original) "玻璃预览原始背景" else "液态玻璃实时预览" }) {
        AmbientBackdropHost(backdrop, Modifier.matchParentSize()) {
            if (useRealBackdrop) {
                AppBackground(
                    style = appearance.background,
                    customImageUri = appearance.customImageUri,
                    modifier = Modifier.fillMaxSize(),
                    builtInWallpaper = appearance.builtInWallpaper,
                    timeGradient = appearance.stylePack == AppStylePack.TIME,
                    cinemaGlow = appearance.stylePack == AppStylePack.CINEMA,
                    wallpaperSoftness = appearance.wallpaperSoftness,
                    ambientMotif = appearance.stylePack.ambientMotif,
                    animateAmbient = false,
                )
            } else {
                // 高反差海报网格与色带压力测试图，直观检验文字清晰度。
                val base = if (dark) listOf(Color(0xFF101B33), Color(0xFF1E3F5E)) else listOf(Color(0xFFA7BFE8), Color(0xFFC2E7E4))
                val bands = if (dark) listOf(Color(0xFF7B57B8), Color(0xFF1E9BA8), Color(0xFFE58C4C))
                else listOf(Color(0xFF7D8EE0), Color(0xFF4CA8C2), Color(0xFFE69462))
                Canvas(Modifier.fillMaxSize()) {
                    drawRect(Brush.linearGradient(base))
                    if (highContrastTest) {
                        val cols = 6
                        val rows = 3
                        val cw = size.width / cols
                        val rh = size.height / rows
                        val palette = listOf(
                            Color(0xFF1A2233), Color(0xFFF2F5FA), Color(0xFFE86A58),
                            Color(0xFF2882A8), Color(0xFFF3C65F), Color(0xFF3E2A64),
                        )
                        for (r in 0 until rows) {
                            for (c in 0 until cols) {
                                drawRect(
                                    color = palette[(r * 2 + c) % palette.size].copy(alpha = 0.78f),
                                    topLeft = Offset(c * cw, r * rh),
                                    size = androidx.compose.ui.geometry.Size(cw + 1f, rh + 1f),
                                )
                            }
                        }
                    } else {
                        drawLine(
                            bands[0], Offset(-size.width * .12f, size.height * .88f),
                            Offset(size.width * .56f, size.height * .22f), size.height * .48f, StrokeCap.Round,
                        )
                        drawLine(
                            bands[1], Offset(size.width * .51f, size.height * .80f),
                            Offset(size.width * 1.06f, size.height * .17f), size.height * .42f, StrokeCap.Round,
                        )
                        repeat(12) { index ->
                            val x = size.width * (index + .5f) / 12f
                            drawLine(Color.White.copy(alpha = .14f), Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                        }
                    }
                }
            }
        }
        if (!original) CompositionLocalProvider(
            LocalAmbientBackdrop provides backdrop,
            LocalGlassLight provides light,
        ) {
            Column(
                Modifier.align(Alignment.Center).fillMaxWidth(.88f),
                verticalArrangement = Arrangement.spacedBy(Theme.Space.Small),
            ) {
                val tileHeight = when {
                    tuning.size > 1 -> 52.dp
                    GlassArea.NAVIGATION in tuning -> 56.dp
                    else -> 84.dp
                }
                val columns = if (tuning.size > 4) 4 else 3
                for (tiles in tuning.entries.chunked(columns)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Theme.Space.Small)) {
                        for ((area, state) in tiles) {
                            GlassPreviewTile(area, state, Modifier.weight(1f).height(tileHeight),
                                glassEnabled = area != GlassArea.NAVIGATION || navGlass)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlassPreviewTile(area: GlassArea, state: State<GlassTuning>, modifier: Modifier, glassEnabled: Boolean = true) {
    val navigation = area == GlassArea.NAVIGATION
    val shape = RoundedCornerShape(if (navigation) Theme.Radius.Pill else Theme.Radius.Card)
    val style = when (area) {
        GlassArea.NAVIGATION -> CatalogGlassStyle.BOTTOM_TABS
        GlassArea.CONTINUE, GlassArea.HISTORY, GlassArea.CACHE, GlassArea.PLAYER -> CatalogGlassStyle.SCROLL
        GlassArea.POSTER -> CatalogGlassStyle.OSHIN_POSTER
        GlassArea.PANELS -> CatalogGlassStyle.OSHIN_PANEL
    }
    val tileContent: @Composable () -> Unit = {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            if (navigation) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(Theme.IconPaths.Home, Modifier.size(17.dp))
                    AppIcon(Theme.IconPaths.Play, Modifier.size(17.dp), filled = true)
                    AppIcon(Theme.IconPaths.Library, Modifier.size(17.dp))
                }
            } else AppText(area.label, style = Theme.Type.Label, maxLines = 1)
        }
    }
    if (glassEnabled) CompositionLocalProvider(LocalGlassTuning provides state) {
        AmbientGlassSurface(modifier, shape = shape, lightResponse = false, style = style) {
            tileContent()
        }
    } else {
        Box(modifier.clip(shape).background(Theme.NavGlass.FallbackFill)) { tileContent() }
    }
}
