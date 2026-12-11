package com.moying.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

private data class StylePackGroup(val title: String, val packs: List<AppStylePack>)

private val StylePackGroups = listOf(
    StylePackGroup("意境壁纸", listOf(AppStylePack.INK_BAMBOO, AppStylePack.ABYSS_JELLY)),
    StylePackGroup(
        "二次元与动画",
        listOf(
            AppStylePack.SAKURA_ANIME, AppStylePack.CYBER_POP,
            AppStylePack.NEKO_STARLIGHT, AppStylePack.GOAT_AND_WOLF,
        ),
    ),
    StylePackGroup("动态光影", listOf(AppStylePack.CINEMA, AppStylePack.TIME, AppStylePack.VINYL_FILM, AppStylePack.PRISM_AURORA)),
    StylePackGroup("纯色", listOf(AppStylePack.ORIGINAL, AppStylePack.OBSIDIAN, AppStylePack.WARM_PAPER)),
)

internal fun backgroundSummary(appearance: AppAppearanceState): String = when (appearance.background) {
    AppBackgroundStyle.BUILT_IN -> appearance.builtInWallpaper?.label ?: appearance.background.label
    AppBackgroundStyle.CUSTOM, AppBackgroundStyle.SOLID, AppBackgroundStyle.BLUE, AppBackgroundStyle.SAND ->
        appearance.background.label
}

@Composable
internal fun StylePacksSubpage(appearance: AppAppearanceState) {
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
internal fun BackgroundSubpage(appearance: AppAppearanceState, onChooseImage: () -> Unit) {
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
internal fun SkinSubpage(appearance: AppAppearanceState) {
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
internal fun PlaybackEngineSubpage(appearance: AppAppearanceState) {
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
