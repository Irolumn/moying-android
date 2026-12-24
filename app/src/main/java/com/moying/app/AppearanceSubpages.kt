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
internal fun StylePacksSubpage(appearance: AppAppearanceState, previewMovie: Movie?) {
    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(Theme.Space.Large),
        verticalArrangement = Arrangement.spacedBy(Theme.Space.Large),
    ) {
        AppText("主题试映", style = Theme.Type.Title)
        AppText("轻点即可切换。暗场、场刊和票根分别记住深浅模式。", style = Theme.Type.Caption, color = Theme.Colors.Secondary)
        SignaturePreview(appearance, previewMovie)
        AppText("经典主题", style = Theme.Type.Title)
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
