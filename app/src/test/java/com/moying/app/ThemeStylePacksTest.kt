package com.moying.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.moying.app.AmbientMotif.*
import com.moying.app.AppStylePack.*
import com.moying.app.IconPack.ANIME
import com.moying.app.IconPack.MINIMAL
import com.moying.app.SliderSkin.*
import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeStylePacksTest {
    private data class Defaults(val label: String, val skin: SliderSkin, val icons: IconPack, val motif: AmbientMotif)

    @After
    fun restoreOriginalTheme() {
        Theme.applyAppearance(dark = true, stylePack = ORIGINAL)
    }

    @Test
    fun allPacksKeepTheirNamesAndDefaults() {
        val expected = mapOf(
            DARKROOM to Defaults("暗场", LIQUID_GLASS, MINIMAL, NONE),
            JOURNAL to Defaults("墨映周刊", LIQUID_GLASS, MINIMAL, NONE),
            RADIO to Defaults("午夜电台", STAR_COMET, MINIMAL, NONE),
            CONTACT to Defaults("胶片档案", FILM_REEL, MINIMAL, NONE),
            THEATRE to Defaults("首映剧场", LIQUID_GLASS, MINIMAL, NONE),
            ADMISSION to Defaults("票根", FILM_REEL, MINIMAL, NONE),
            ORIGINAL to Defaults("原版", LIQUID_GLASS, MINIMAL, NONE),
            OBSIDIAN to Defaults("汽水", STAR_COMET, MINIMAL, AURORA_BUBBLES),
            WARM_PAPER to Defaults("蜜桃", LIQUID_GLASS, MINIMAL, SUNSET_ORBS),
            TIME to Defaults("时间主题", STAR_COMET, MINIMAL, TIME_LIGHT),
            CINEMA to Defaults("影院氛围", STAR_COMET, MINIMAL, CINEMA_LIGHT),
            VINYL_FILM to Defaults("黑胶胶片", FILM_REEL, MINIMAL, FILM_GRAIN_LIGHT),
            PRISM_AURORA to Defaults("琉璃极光", STAR_COMET, MINIMAL, AURORA_RIBBON),
        )
        assertEquals(expected.keys, AppStylePack.entries.toSet())
        for ((pack, defaults) in expected) {
            assertEquals(pack.name, defaults, Defaults(pack.label, pack.defaultSliderSkin, pack.defaultIconPack, pack.ambientMotif))
        }
    }

    @Test
    fun appliesBothModesAndThemeDefaults() {
        // 时间主题取午夜锚点。影院取色依赖 Android 的 RGBToHSV。
        val backgrounds = mapOf(
            DARKROOM to (Color(0xFF0D0E10) to Color(0xFFF6F5F2)),
            JOURNAL to (Color(0xFF201B17) to Color(0xFFF4EFE3)),
            ADMISSION to (Color(0xFF092829) to Color(0xFFE2EEE2)),
            RADIO to (Color(0xFF081325) to Color(0xFFE6EFF6)),
            CONTACT to (Color(0xFF171816) to Color(0xFFEAE8E1)),
            THEATRE to (Color(0xFF1B0B12) to Color(0xFFFFF6E7)),
            ORIGINAL to (Color(0xFF0D1016) to Color(0xFFF2F4F7)),
            OBSIDIAN to (Color(0xFF08131E) to Color(0xFFE8FBF8)),
            WARM_PAPER to (Color(0xFF1B101E) to Color(0xFFFFF3EE)),
            TIME to (Color(0xFF141423) to Color(0xFFECEBFC)),
            VINYL_FILM to (Color(0xFF14110F) to Color(0xFFF3ECE1)),
            PRISM_AURORA to (Color(0xFF071119) to Color(0xFFE9F6F5)),
        )
        assertEquals(AppStylePack.entries.toSet() - CINEMA, backgrounds.keys)
        for ((pack, colors) in backgrounds) {
            for (dark in listOf(true, false)) {
                Theme.applyAppearance(dark, pack, sliderSkin = SliderSkin.FOLLOW_THEME, iconPack = IconPack.FOLLOW_THEME)
                assertEquals(pack, Theme.stylePack)
                assertEquals(dark, Theme.isDark)
                assertEquals(pack.defaultSliderSkin, Theme.effectiveSliderSkin)
                assertEquals(pack.defaultIconPack == ANIME, Theme.isAnimeIcons)
                val anchor = if (dark) colors.first else colors.second
                val expected = if (pack == TIME) lerp(anchor, anchor, 0f) else anchor
                assertEquals("$pack dark=$dark", expected, Theme.Colors.Background)
            }
        }
    }

    @Test
    fun signaturePreviewsMatchBothModes() {
        val packs = listOf(JOURNAL, DARKROOM, ADMISSION, RADIO, CONTACT, THEATRE)
        assertEquals(packs.toSet(), AppStylePack.entries.filter { it.isSignature }.toSet())
        assertEquals(packs.size, packs.map { it.modeKey }.distinct().size)
        for (pack in packs) {
            val preview = requireNotNull(Theme.previewSwatchFor(pack)) { pack.name }
            for (dark in listOf(true, false)) {
                Theme.applyAppearance(dark, pack)
                assertEquals(pack.name, Theme.Colors.Background, if (dark) preview.darkBg else preview.lightBg)
                assertEquals(pack.name, Theme.Colors.Surface, if (dark) preview.darkCard else preview.lightCard)
                assertEquals(pack.name, Theme.Colors.Accent, if (dark) preview.darkAccent else preview.lightAccent)
            }
        }
    }

    @Test
    fun everyIllustratedThumbHasItsOwnWebp() {
        val paths = SliderSkin.entries.filter { it != LIQUID_GLASS && it != SliderSkin.FOLLOW_THEME }.map { skin ->
            val path = requireNotNull(SliderThumbSprites.assetPathFor(skin)) { skin.name }
            assertAsset("thumbs", path)
            path
        }
        assertEquals(paths.size, paths.distinct().size)
        assertEquals("thumbs/ink_ripple.webp", SliderThumbSprites.assetPathFor(INK_RIPPLE))
        assertEquals("thumbs/jelly_glow.webp", SliderThumbSprites.assetPathFor(JELLY_GLOW))
        assertEquals("thumbs/film_reel.webp", SliderThumbSprites.assetPathFor(FILM_REEL))
    }

    private fun assertAsset(folder: String, path: String) {
        val assets = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }
        assertTrue(path, path.startsWith("$folder/") && path.endsWith(".webp"))
        assertTrue(path, File(assets, path).isFile)
    }
}
