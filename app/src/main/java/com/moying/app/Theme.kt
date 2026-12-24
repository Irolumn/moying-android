package com.moying.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** 所有视觉数值集中于此；Screen 只引用语义化常量。 */
object Theme {
    private data class AppliedAppearance(
        val dark: Boolean,
        val stylePack: AppStylePack,
        val minute: Int = 0,
        val timePalette: Palette? = null,
        val cinemaSeed: Color? = null,
        val cinemaPalette: Palette? = null,
        val sliderSkin: SliderSkin = SliderSkin.LIQUID_GLASS,
        val iconPack: IconPack = IconPack.MINIMAL,
    )

    private data class Palette(
        val background: Color,
        val surface: Color,
        val elevated: Color,
        val border: Color,
        val text: Color,
        val secondary: Color,
        val muted: Color,
        val accent: Color,
        val accentSurface: Color,
    ) {
        val readableMuted = ThemeContrast.readable(muted, background, surface, elevated)
        val readableAccent = ThemeContrast.readable(accent, background, surface, elevated)
        val onAccent = ThemeContrast.foreground(readableAccent)
    }

    private val darkroomDark = Palette(
        Color(0xFF0D0E10), Color(0xFF18191C), Color(0xFF28292D), Color(0xFF3D3C3B),
        Color(0xFFFAF9F6), Color(0xFFBCBFC5), Color(0xFF96999E), Color(0xFFF1C492), Color(0xFF453424),
    )
    private val darkroomLight = Palette(
        Color(0xFFF6F5F2), Color(0xFFFFFFFF), Color(0xFFE9E6E1), Color(0xFFCFCBC4),
        Color(0xFF19191A), Color(0xFF514F4D), Color(0xFF66625F), Color(0xFF8C4518), Color(0xFFF2DCC6),
    )
    private val journalDark = Palette(
        Color(0xFF201B17), Color(0xFF2B2520), Color(0xFF382E28), Color(0xFF685246),
        Color(0xFFF9F0DD), Color(0xFFD4C5B3), Color(0xFFB2A491), Color(0xFFFF9D83), Color(0xFF593026),
    )
    private val journalLight = Palette(
        Color(0xFFF4EFE3), Color(0xFFFFFAEF), Color(0xFFE9E1D0), Color(0xFFB8A790),
        Color(0xFF221E1A), Color(0xFF5D5146), Color(0xFF706456), Color(0xFFA42D20), Color(0xFFF0D3C5),
    )
    private val admissionDark = Palette(
        Color(0xFF092829), Color(0xFF103436), Color(0xFF194345), Color(0xFF366061),
        Color(0xFFF1F7ED), Color(0xFFBBD7CE), Color(0xFF98BDB5), Color(0xFFD3F99B), Color(0xFF264F3F),
    )
    private val admissionLight = Palette(
        Color(0xFFE2EEE2), Color(0xFFF6FBF4), Color(0xFFD0E6D7), Color(0xFF89B6A3),
        Color(0xFF123334), Color(0xFF35524D), Color(0xFF45655D), Color(0xFF095747), Color(0xFFBADBB8),
    )

    private fun darkroom(dark: Boolean, seed: Color?): Palette {
        val base = if (dark) darkroomDark else darkroomLight
        if (seed == null) return base
        val tint = lerp(seed, if (dark) Color.White else Color.Black, if (dark) .39f else .36f)
        return base.copy(accent = tint, accentSurface = lerp(base.surface, tint, .21f))
    }

    private val originalDark = Palette(
        Color(0xFF0D1016), Color(0xFF181D26), Color(0xFF252D3A), Color(0xFF303A48),
        Color(0xFFF5F7FB), Color(0xFFB0BAC9), Color(0xFF8B98AB), Color(0xFF7EAEFF), Color(0xFF253954),
    )
    private val originalLight = Palette(
        Color(0xFFF2F4F7), Color(0xFFFDFEFF), Color(0xFFE4EAF1), Color(0xFFD2DAE4),
        Color(0xFF18202B), Color(0xFF526174), Color(0xFF566375), Color(0xFF0760BD), Color(0xFFDDEBFC),
    )
    // 极光汽水（OBSIDIAN 槽位）：冰青极光与薄荷冷感，年轻清透高辨识度。
    private val obsidianDark = Palette(
        Color(0xFF08131E), Color(0xFF102030), Color(0xFF183046), Color(0xFF274763),
        Color(0xFFF0FDFF), Color(0xFF9BD6E0), Color(0xFF6FA8B5), Color(0xFF4BF5D3), Color(0xFF143F42),
    )
    private val obsidianLight = Palette(
        Color(0xFFE8FBF8), Color(0xFFFFFFFF), Color(0xFFD4F3EE), Color(0xFFAFDFD8),
        Color(0xFF0E2A35), Color(0xFF2E5D6B), Color(0xFF477380), Color(0xFF00838F), Color(0xFFC2F2EB),
    )
    // 日落蜜桃（WARM_PAPER 槽位）：元气珊瑚蜜桃与暮色莓紫，明快温柔不沉闷。
    private val warmPaperDark = Palette(
        Color(0xFF1B101E), Color(0xFF28192C), Color(0xFF38243E), Color(0xFF54375C),
        Color(0xFFFFF4F2), Color(0xFFE2BAC8), Color(0xFFB88FA0), Color(0xFFFF8A75), Color(0xFF4F2536),
    )
    private val warmPaperLight = Palette(
        Color(0xFFFFF3EE), Color(0xFFFFFFFF), Color(0xFFFFE3D9), Color(0xFFF2C6BA),
        Color(0xFF331826), Color(0xFF6B3C50), Color(0xFF7F4F64), Color(0xFFC93363), Color(0xFFFFDCE7),
    )
    // 樱漫物语：新海诚春日晴空蓝与透明樱花粉。
    private val sakuraAnimeDark = Palette(
        Color(0xFF181322), Color(0xFF241D32), Color(0xFF332946), Color(0xFF4D3F68),
        Color(0xFFFFF6FA), Color(0xFFDEC7DF), Color(0xFFB59CBC), Color(0xFFFF8EC7), Color(0xFF4C2948),
    )
    private val sakuraAnimeLight = Palette(
        Color(0xFFEFF7FF), Color(0xFFFFFFFF), Color(0xFFFFEAF3), Color(0xFFE8CBE0),
        Color(0xFF242342), Color(0xFF514E73), Color(0xFF66628A), Color(0xFFD6337C), Color(0xFFFFD8EB),
    )
    // 电音赛博：深靛夜空配电光青 #3BF5FF 与霓虹玫粉。
    private val cyberPopDark = Palette(
        Color(0xFF0A0E22), Color(0xFF131A38), Color(0xFF1D2750), Color(0xFF304178),
        Color(0xFFF2F8FF), Color(0xFFB2CCF5), Color(0xFF82A0D4), Color(0xFF3BF5FF), Color(0xFF183E58),
    )
    private val cyberPopLight = Palette(
        Color(0xFFEEF4FF), Color(0xFFFFFFFF), Color(0xFFDFE8FF), Color(0xFFBFCFF8),
        Color(0xFF141B42), Color(0xFF3C497E), Color(0xFF526094), Color(0xFF6C2BFF), Color(0xFFE5DAFF),
    )
    // 星夜喵电台：Lo-Fi 紫调星空配奶油星光黄与柔紫。
    private val nekoStarlightDark = Palette(
        Color(0xFF131227), Color(0xFF1E1C3A), Color(0xFF2B2852), Color(0xFF423E75),
        Color(0xFFFDF9F0), Color(0xFFCFC9EA), Color(0xFFA39CC7), Color(0xFFFFE08A), Color(0xFF3B345E),
    )
    private val nekoStarlightLight = Palette(
        Color(0xFFF3F0FF), Color(0xFFFFFFFF), Color(0xFFE8E2FC), Color(0xFFCFC4F5),
        Color(0xFF231E46), Color(0xFF4E477A), Color(0xFF645D91), Color(0xFF6A42C2), Color(0xFFE4D9FF),
    )
    // 时间主题 24 小时昼夜渐变锚点色板（仅内部时间插值使用）。
    private val timeDuskDark = Palette(
        Color(0xFF1D1718), Color(0xFF2A2022), Color(0xFF392C2E), Color(0xFF524046),
        Color(0xFFFFF3EE), Color(0xFFE7CDC8), Color(0xFFBEA4A4), Color(0xFFEDB3AE), Color(0xFF4F3337),
    )
    private val timeDuskLight = Palette(
        Color(0xFFF7EDE8), Color(0xFFFFF9F5), Color(0xFFEEDFD9), Color(0xFFE1C6BD),
        Color(0xFF372627), Color(0xFF62474B), Color(0xFF775A5B), Color(0xFF883E50), Color(0xFFF0D8D8),
    )
    private val timeMidnightDark = Palette(
        Color(0xFF141423), Color(0xFF1D2030), Color(0xFF2C3046), Color(0xFF414967),
        Color(0xFFF4F0FF), Color(0xFFD3CFEB), Color(0xFFACAED0), Color(0xFFBEC4FF), Color(0xFF383B65),
    )
    private val timeMidnightLight = Palette(
        Color(0xFFECEBFC), Color(0xFFF8F7FF), Color(0xFFE4E1F6), Color(0xFFD1CBEA),
        Color(0xFF252345), Color(0xFF4B4770), Color(0xFF625D80), Color(0xFF4D45A8), Color(0xFFE3DDFC),
    )
    private val timeDawnDark = Palette(
        Color(0xFF25150C), Color(0xFF342014), Color(0xFF442B1B), Color(0xFF684328),
        Color(0xFFFFF3DF), Color(0xFFF3D2B8), Color(0xFFDAB296), Color(0xFFFFB575), Color(0xFF593021),
    )
    private val timeDawnLight = Palette(
        Color(0xFFFFF2DC), Color(0xFFFFF9EB), Color(0xFFFBE5CB), Color(0xFFEDC8A6),
        Color(0xFF402316), Color(0xFF6C412B), Color(0xFF815136), Color(0xFFA43B17), Color(0xFFFFD7B4),
    )
    private val timeNoonDark = Palette(
        Color(0xFF0D2421), Color(0xFF16312B), Color(0xFF21423A), Color(0xFF326457),
        Color(0xFFE8FFF5), Color(0xFFC3F0DF), Color(0xFF9DCCBA), Color(0xFF75F2C2), Color(0xFF1F5345),
    )
    private val timeNoonLight = Palette(
        Color(0xFFE5FAEE), Color(0xFFF3FFF8), Color(0xFFD3F2E3), Color(0xFFAADCC8),
        Color(0xFF14352C), Color(0xFF2F5B4E), Color(0xFF456D5E), Color(0xFF05614F), Color(0xFFBAEEDB),
    )
    private val timeEveningDark = Palette(
        Color(0xFF2B1026), Color(0xFF3C1733), Color(0xFF4A2041), Color(0xFF713161),
        Color(0xFFFFF1F8), Color(0xFFF7C9E4), Color(0xFFDFA5C9), Color(0xFFFFA1DB), Color(0xFF652656),
    )
    private val timeEveningLight = Palette(
        Color(0xFFFFE7F3), Color(0xFFFFF5FB), Color(0xFFF8D4EA), Color(0xFFE8ACD2),
        Color(0xFF481B3A), Color(0xFF6D3159), Color(0xFF7F426C), Color(0xFF9B166B), Color(0xFFF6B9DF),
    )
    private val goatAndWolfDark = Palette(
        Color(0xFF10232A), Color(0xFF18323A), Color(0xFF21414B), Color(0xFF4A7078),
        Color(0xFFF3FCFF), Color(0xFFD2E6E9), Color(0xFFABC7CE), Color(0xFFACF0C5), Color(0xFF24574D),
    )
    private val goatAndWolfLight = Palette(
        Color(0xFFE7F5FF), Color(0xFFF6FCFF), Color(0xFFD9EFF9), Color(0xFFAFD4E3),
        Color(0xFF153444), Color(0xFF305666), Color(0xFF406272), Color(0xFF14614D), Color(0xFFCCEDCE),
    )

    private val inkBambooDark = Palette(
        Color(0xFF0A1413), Color(0xFF132220), Color(0xFF1C302D), Color(0xFF2D4B46),
        Color(0xFFF0F8F4), Color(0xFFB0CFC6), Color(0xFF7EA298), Color(0xFF4CE0B3), Color(0xFF153D34),
    )
    private val inkBambooLight = Palette(
        Color(0xFFECF3EE), Color(0xFFF7FBF8), Color(0xFFDCEBE3), Color(0xFFB8D4C7),
        Color(0xFF142622), Color(0xFF365951), Color(0xFF4E736A), Color(0xFF167B65), Color(0xFFC8ECE0),
    )
    private val abyssJellyDark = Palette(
        Color(0xFF06111F), Color(0xFF0E1F36), Color(0xFF172E4E), Color(0xFF294A75),
        Color(0xFFEFF9FF), Color(0xFFA6CBE8), Color(0xFF729CC0), Color(0xFF3EE7FF), Color(0xFF133B57),
    )
    private val abyssJellyLight = Palette(
        Color(0xFFE7F5FA), Color(0xFFF7FCFE), Color(0xFFD2ECF6), Color(0xFFAAD2E4),
        Color(0xFF0E2538), Color(0xFF2E5673), Color(0xFF47728F), Color(0xFF0A75AD), Color(0xFFC5E8F7),
    )
    private val vinylFilmDark = Palette(
        Color(0xFF14110F), Color(0xFF201A17), Color(0xFF2D2420), Color(0xFF473932),
        Color(0xFFFAF3EB), Color(0xFFD6C2B2), Color(0xFFA68E7D), Color(0xFFF2A65A), Color(0xFF452C1B),
    )
    private val vinylFilmLight = Palette(
        Color(0xFFF3ECE1), Color(0xFFFAF6EE), Color(0xFFE7DAC7), Color(0xFFD0BD9F),
        Color(0xFF2E2017), Color(0xFF634836), Color(0xFF7D614D), Color(0xFFB85228), Color(0xFFF3D5C0),
    )
    private val prismAuroraDark = Palette(
        Color(0xFF071119), Color(0xFF101F2D), Color(0xFF182E42), Color(0xFF294A66),
        Color(0xFFECFCF6), Color(0xFFA7D2CA), Color(0xFF75A39E), Color(0xFF4AF2A1), Color(0xFF123E38),
    )
    private val prismAuroraLight = Palette(
        Color(0xFFE9F6F5), Color(0xFFF6FCFC), Color(0xFFD4EFEA), Color(0xFFABD6CF),
        Color(0xFF102A2C), Color(0xFF2F5E62), Color(0xFF4A787C), Color(0xFF0F8278), Color(0xFFC2ECE4),
    )

    private data class TimeAnchor(val hour: Int, val light: Palette, val dark: Palette)

    private val timeAnchors = listOf(
        TimeAnchor(0, timeMidnightLight, timeMidnightDark),
        TimeAnchor(4, originalLight, originalDark),
        TimeAnchor(7, timeDawnLight, timeDawnDark),
        TimeAnchor(12, timeNoonLight, timeNoonDark),
        TimeAnchor(16, originalLight, originalDark),
        TimeAnchor(19, timeDuskLight, timeDuskDark),
        TimeAnchor(21, timeEveningLight, timeEveningDark),
        TimeAnchor(24, timeMidnightLight, timeMidnightDark),
    )

    private fun paletteAtTime(dark: Boolean, minute: Int): Palette {
        val nextIndex = timeAnchors.indexOfFirst { it.hour * 60 > minute }
        val start = timeAnchors[nextIndex - 1]
        val end = timeAnchors[nextIndex]
        val fraction = (minute - start.hour * 60).toFloat() / ((end.hour - start.hour) * 60)
        val blend = fraction * fraction * (3f - 2f * fraction)
        val from = if (dark) start.dark else start.light
        val to = if (dark) end.dark else end.light
        return Palette(
            background = lerp(from.background, to.background, blend),
            surface = lerp(from.surface, to.surface, blend),
            elevated = lerp(from.elevated, to.elevated, blend),
            border = lerp(from.border, to.border, blend),
            text = lerp(from.text, to.text, blend),
            secondary = lerp(from.secondary, to.secondary, blend),
            muted = lerp(from.muted, to.muted, blend),
            accent = lerp(from.accent, to.accent, blend),
            accentSurface = lerp(from.accentSurface, to.accentSurface, blend),
        )
    }

    private fun cinemaPalette(dark: Boolean, seed: Color?): Palette {
        val baseSeed = seed ?: if (dark) Color(0xFF4F7AC7) else Color(0xFF285EA8)
        val hsv = FloatArray(3)
        android.graphics.Color.RGBToHSV(
            (baseSeed.red * 255f).toInt().coerceIn(0, 255),
            (baseSeed.green * 255f).toInt().coerceIn(0, 255),
            (baseSeed.blue * 255f).toInt().coerceIn(0, 255),
            hsv,
        )
        val hue = hsv[0]
        val sat = hsv[1].coerceIn(0.22f, 0.72f)
        fun hsvColor(s: Float, v: Float): Color =
            Color(android.graphics.Color.HSVToColor(floatArrayOf(hue, s.coerceIn(0f, 1f), v.coerceIn(0f, 1f))))
        return if (dark) {
            Palette(
                background = hsvColor(sat * 0.45f, 0.10f),
                surface = hsvColor(sat * 0.42f, 0.16f),
                elevated = hsvColor(sat * 0.38f, 0.23f),
                border = hsvColor(sat * 0.36f, 0.34f),
                text = hsvColor(sat * 0.08f, 0.97f),
                secondary = hsvColor(sat * 0.14f, 0.80f),
                muted = hsvColor(sat * 0.18f, 0.64f),
                accent = hsvColor(sat.coerceAtLeast(0.42f), 0.94f),
                accentSurface = hsvColor(sat * 0.68f, 0.34f),
            )
        } else {
            Palette(
                background = hsvColor(sat * 0.12f, 0.96f),
                surface = hsvColor(sat * 0.06f, 0.99f),
                elevated = hsvColor(sat * 0.18f, 0.91f),
                border = hsvColor(sat * 0.24f, 0.82f),
                text = hsvColor(sat * 0.55f, 0.17f),
                secondary = hsvColor(sat * 0.36f, 0.38f),
                muted = hsvColor(sat * 0.28f, 0.48f),
                accent = hsvColor((sat * 1.15f).coerceAtMost(0.85f), 0.62f),
                accentSurface = hsvColor(sat * 0.26f, 0.92f),
            )
        }
    }

    private var appearance by mutableStateOf(AppliedAppearance(true, AppStylePack.ORIGINAL))
    private var animatedPalette by mutableStateOf<Palette?>(null)
    val isDark: Boolean get() = appearance.dark
    val stylePack: AppStylePack get() = appearance.stylePack
    val effectiveSliderSkin: SliderSkin get() = appearance.sliderSkin
    val isAnimeIcons: Boolean get() = appearance.iconPack == IconPack.ANIME
    private val isOriginal: Boolean get() = appearance.stylePack == AppStylePack.ORIGINAL
    private val targetPalette: Palette get() = when (appearance.stylePack) {
        AppStylePack.DARKROOM -> appearance.cinemaPalette ?: darkroom(isDark, null)
        AppStylePack.JOURNAL -> if (isDark) journalDark else journalLight
        AppStylePack.ADMISSION -> if (isDark) admissionDark else admissionLight
        AppStylePack.INK_BAMBOO -> if (isDark) inkBambooDark else inkBambooLight
        AppStylePack.ABYSS_JELLY -> if (isDark) abyssJellyDark else abyssJellyLight
        AppStylePack.VINYL_FILM -> if (isDark) vinylFilmDark else vinylFilmLight
        AppStylePack.PRISM_AURORA -> if (isDark) prismAuroraDark else prismAuroraLight
        AppStylePack.ORIGINAL -> if (isDark) originalDark else originalLight
        AppStylePack.OBSIDIAN -> if (isDark) obsidianDark else obsidianLight
        AppStylePack.WARM_PAPER -> if (isDark) warmPaperDark else warmPaperLight
        AppStylePack.SAKURA_ANIME -> if (isDark) sakuraAnimeDark else sakuraAnimeLight
        AppStylePack.CYBER_POP -> if (isDark) cyberPopDark else cyberPopLight
        AppStylePack.NEKO_STARLIGHT -> if (isDark) nekoStarlightDark else nekoStarlightLight
        AppStylePack.CINEMA -> appearance.cinemaPalette ?: cinemaPalette(isDark, appearance.cinemaSeed)
        AppStylePack.TIME -> checkNotNull(appearance.timePalette)
        AppStylePack.GOAT_AND_WOLF -> if (isDark) goatAndWolfDark else goatAndWolfLight
    }
    private val palette: Palette get() = animatedPalette ?: targetPalette

    /** 深浅、主题套装或动态海报取色变化时，在约 300ms 内平滑插值整套语义色板（尊重减弱动画）。 */
    @Composable
    fun AnimatePaletteTransitions() {
        val target = targetPalette
        val reduced = LocalReducedMotion.current
        val spec = AppleMotion.colorSmooth(reduced)
        val bg by animateColorAsState(target.background, spec, label = "theme-bg")
        val sf by animateColorAsState(target.surface, spec, label = "theme-surface")
        val el by animateColorAsState(target.elevated, spec, label = "theme-elevated")
        val bd by animateColorAsState(target.border, spec, label = "theme-border")
        val tx by animateColorAsState(target.text, spec, label = "theme-text")
        val sc by animateColorAsState(target.secondary, spec, label = "theme-secondary")
        val mt by animateColorAsState(target.muted, spec, label = "theme-muted")
        val ac by animateColorAsState(target.accent, spec, label = "theme-accent")
        val asu by animateColorAsState(target.accentSurface, spec, label = "theme-accent-surface")
        val current = Palette(bg, sf, el, bd, tx, sc, mt, ac, asu)
        SideEffect {
            animatedPalette = if (current == target) null else current
        }
    }

    internal data class PackPreviewSwatch(
        val darkBg: Color,
        val darkCard: Color,
        val darkAccent: Color,
        val lightBg: Color,
        val lightCard: Color,
        val lightAccent: Color,
    )

    private fun signatureSwatch(dark: Palette, light: Palette) = PackPreviewSwatch(
        dark.background, dark.surface, dark.accent, light.background, light.surface, light.accent,
    )

    internal fun previewSwatchFor(pack: AppStylePack): PackPreviewSwatch? = when (pack) {
        AppStylePack.DARKROOM -> signatureSwatch(darkroomDark, darkroomLight)
        AppStylePack.JOURNAL -> signatureSwatch(journalDark, journalLight)
        AppStylePack.ADMISSION -> signatureSwatch(admissionDark, admissionLight)
        AppStylePack.ORIGINAL -> PackPreviewSwatch(
            originalDark.background, originalDark.surface, originalDark.accent,
            originalLight.background, originalLight.surface, originalLight.accent,
        )
        AppStylePack.OBSIDIAN -> PackPreviewSwatch(
            obsidianDark.background, obsidianDark.surface, obsidianDark.accent,
            obsidianLight.background, obsidianLight.surface, obsidianLight.accent,
        )
        AppStylePack.WARM_PAPER -> PackPreviewSwatch(
            warmPaperDark.background, warmPaperDark.surface, warmPaperDark.accent,
            warmPaperLight.background, warmPaperLight.surface, warmPaperLight.accent,
        )
        else -> null
    }

    /** 深浅、配色、滑块与图标皮肤一起更新，应用内各区域读取同一套外观。 */
    fun applyAppearance(
        dark: Boolean,
        stylePack: AppStylePack = AppStylePack.ORIGINAL,
        minuteOfDay: Int = 0,
        cinemaSeed: Color? = null,
        sliderSkin: SliderSkin = stylePack.defaultSliderSkin,
        iconPack: IconPack = stylePack.defaultIconPack,
    ) {
        val minute = if (stylePack == AppStylePack.TIME) Math.floorMod(minuteOfDay, 24 * 60) else 0
        val seed = if (stylePack.tracksPoster) cinemaSeed else null
        val resolvedSlider = if (sliderSkin == SliderSkin.FOLLOW_THEME) stylePack.defaultSliderSkin else sliderSkin
        val resolvedIcons = if (iconPack == IconPack.FOLLOW_THEME) stylePack.defaultIconPack else iconPack
        if (appearance.dark == dark && appearance.stylePack == stylePack &&
            appearance.minute == minute && appearance.cinemaSeed == seed &&
            appearance.sliderSkin == resolvedSlider && appearance.iconPack == resolvedIcons
        ) return
        val timePalette = if (stylePack == AppStylePack.TIME) paletteAtTime(dark, minute) else null
        val dynamic = when (stylePack) {
            AppStylePack.CINEMA -> cinemaPalette(dark, seed)
            AppStylePack.DARKROOM -> darkroom(dark, seed)
            else -> null
        }
        appearance = AppliedAppearance(dark, stylePack, minute, timePalette, seed, dynamic, resolvedSlider, resolvedIcons)
    }

    object Colors {
        val Background get() = palette.background
        val Surface get() = palette.surface
        val Elevated get() = palette.elevated
        val Border get() = palette.border
        val Text get() = palette.text
        val Secondary get() = palette.secondary
        val Muted get() = palette.readableMuted
        val Accent get() = palette.readableAccent
        val AccentSurface get() = palette.accentSurface
        val OnMedia = Color(0xFFF7F9FF)
        val OnAccent get() = palette.onAccent
        val OnDanger get() = ThemeContrast.foreground(Danger)
        val MediaSecondary = Color(0xFFD3DAE5)
        val Black = Color(0xFF000000)
        val Overlay = Color(0xB3000000)
        val PlayerControls = Color(0x99000000)
        val Buffered = Color(0xFF6D707A)
        val Transparent = Color.Transparent
        val BatteryCharging = Color(0xFF6DD49B)
        val BatteryLow get() = if (isDark) Color(0xFFFF7B84) else Color(0xFFC83A46)
        val Danger get() = BatteryLow
        val Success get() = if (isDark) Color(0xFF5CE09A) else Color(0xFF137A48)
        val Warning get() = if (isDark) Color(0xFFFFC567) else Color(0xFFA85D00)
        val PosterFallback get() = when {
            !isOriginal -> palette.elevated
            isDark -> Color(0xFF252D39)
            else -> Color(0xFFDDE4EC)
        }
    }
    object Glass {
        val Fill get() = if (isOriginal) {
            if (isDark) Color(0x941C2738) else Color(0xA3F8FBFF)
        } else palette.surface.copy(alpha = if (isDark) .58f else .64f)
        val FieldFill get() = if (isOriginal) {
            if (isDark) Color(0x8C101A29) else Color(0xB3F7FBFF)
        } else palette.surface.copy(alpha = if (isDark) .55f else .70f)
        val SelectedFill get() = if (isOriginal) {
            if (isDark) Color(0x7A354E73) else Color(0x995B9DDD)
        } else palette.accentSurface.copy(alpha = if (isDark) .72f else .82f)
        val RimLight get() = if (isDark) Color(0x10FFFFFF) else Color(0x48FFFFFF)
        val RimQuiet get() = if (isDark) Color(0x06FFFFFF) else Color(0x18647892)
        val RimBottom get() = if (isDark) Color(0x1E000000) else Color(0x28849AB4)
        val InnerLight get() = if (isDark) Color(0x14FFFFFF) else Color(0x80FFFFFF)
        val InnerShade get() = if (isDark) Color(0x55000000) else Color(0x12607490)
        val TouchLight get() = if (isDark) Color(0x1FFFFFFF) else Color(0x66FFFFFF)
        val CardTint get() = if (isOriginal) {
            if (isDark) Color(0xFF152338) else Color(0xFFF5FAFF)
        } else palette.surface
        val CardTintAlpha get() = if (isDark) .19f else .26f
        val Edge = .75.dp
        val InnerEdge = 3.dp
        const val LightRadius = 1.4f
        val RefractionPixels = 18.dp
        val LensEdge = 28.dp
        val BlurRadius = 2.dp
        val SpecularWidth = 12.dp
        const val SoftShade = .055f
        const val AmbientReflection = .075f
        const val Saturation = 1.12f
        const val TouchBulge = .035f
        const val ChromaticSplit = .035f
        val RefractedTint = Color(0xFF111722)
        /** 视频浮层液态玻璃主色调：在暗场与黑边上仍呈现通透立体的液态玻璃体量与边缘折射。 */
        val VideoGlassTint = Color(0xFF283446)
        const val RefractedTintAlpha = .22f
        const val RefractionHighlight = .42f
        const val RefractionAlpha = 1f
    }
    object NavGlass {
        const val ForegroundZ = 1f
        const val IconScaleRest = 1f
        const val IconScalePeak = 1.2f
        const val IconInfluenceRadius = 1f
        val FallbackFill get() = Tint.copy(alpha = .40f)
        val Tint get() = if (isOriginal) {
            if (isDark) Color(0xFF121212) else Color(0xFFFAFAFA)
        } else palette.surface
        // 亮海报不应透过按钮的中心文字；外圈保留原折射与用户的玻璃参数。
        val ReadingVeil get() = Tint.copy(alpha = if (isDark) .54f else .64f)
        val InactiveText get() = if (isOriginal) {
            if (isDark) Color(0xFFD3DDEC) else Color(0xFF4C5B70)
        } else palette.secondary
        val TopRim get() = if (isDark) Color(0x14FFFFFF) else Color(0xF2FFFFFF)
        val QuietRim get() = if (isDark) Color(0x0AFFFFFF) else Color(0x30536C8A)
        val BottomRim get() = if (isDark) Color(0x33000000) else Color(0x736D87A9)
        val InnerLight get() = if (isDark) Color(0x18FFFFFF) else Color(0x99FFFFFF)
        val InnerShade get() = if (isDark) Color(0x80000000) else Color(0x1A60748C)
        val CapsuleTop get() = if (isDark) Color(0x1AFFFFFF) else Color(0xB3FFFFFF)
        val CapsuleBottom get() = if (isDark) Color(0x08000000) else Color(0x667CA4D0)
        val CapsuleRim get() = if (isDark) Color(0x14FFFFFF) else Color(0xB3FFFFFF)
        val TouchLight get() = if (isDark) Color(0x18FFFFFF) else Color(0x80FFFFFF)
        val RefractionPixels = 24.dp
        val LensEdge = 24.dp
        val BlurRadius = 8.dp
        // 所附 Catalog 材质：24dp 圆弧透镜、8dp 模糊，中心自然保持平面。
        val SamplePadding = 32.dp
        val CapsuleRefraction = 14.dp
        val CapsuleLensEdge = 10.dp
        val SpecularWidth = .5.dp
        val CaptureMargin = 30.dp
        val OuterStroke = .5.dp
        val InnerStroke = 3.dp
        val BevelInset = 2.dp
        val CapsuleInset = 4.dp
        val CapsuleGap = 0.dp
        val CapsuleStroke = .5.dp
        const val TintAlpha = .4f
        const val ChromaticSplit = 1f
        // 定向转角明暗双瓣玻璃棱：高次幂聚焦迎光角不画白边，同时在浅色亮底保留清晰通透的玻璃厚度轮廓。
        val Highlight get() = if (isDark) .16f else .28f
        const val HighlightFalloff = 1.75f
        const val Saturation = 1.14f
        // 默认主光源 235°（左上方 11 点钟方向）：与向下偏移投影/内阴影保持物理一致。
        const val LightX = -0.57357645f
        const val LightY = -0.81915206f
        const val MaxPress = 1.15f
        const val TouchBulge = .072f
        val ReleaseAmplitude = 2.6.dp
        val ReleaseRadius = 68.dp
        const val SelectionDamping = .68f
        const val SelectionStiffness = 340f
        const val PressDownDamping = .68f
        const val PressDownStiffness = 620f
        const val PressDamping = .64f
        const val PressStiffness = 360f
        const val JellyScaleXDamping = .56f
        const val JellyScaleXStiffness = 340f
        const val JellyScaleYDamping = .64f
        const val JellyScaleYStiffness = 290f
        const val JellyOffsetDamping = .62f
        const val JellyOffsetStiffness = 320f
        const val PressStretch = .028f
        const val PressSquash = .09f
        const val VelocityStretch = .048f
        const val MaxVelocityStretch = .14f
        const val TouchFollow = 0f
        const val CapsuleTintAlpha = .10f
        const val TouchRadius = .78f
        const val PressMillis = 130
        val TetherUp = 12.dp
        val TetherDown = 4.dp
        val HorizontalTether = 4.5.dp
        val SwipeSlop = 8.dp
        const val TetherStiffness = 350f
        const val TetherDamping = .72f
        const val TetherFollow = .36f
        const val TetherSpeed = 1400f
        const val TetherScaleX = .028f
        const val TetherScaleY = .048f
        const val SwipeCommitFraction = .18f
        const val SwipeRubber = .26f
        const val MaxSwipeVelocity = 10f
    }
    object PagerMotion {
        val PageNames = listOf("首页", "片库")
        const val PageCount = 2
        const val HomePage = 0
        const val HistoryPage = 1
        const val AdjacentPages = 1
        const val VisibleEpsilon = .001f
        const val SettleDamping = .78f
        const val SettleStiffness = 620f
        const val VelocityStiffness = 30f
        const val SettleVisibilityThresholdPx = 8f
    }
    object CatalogGlass {
        val ScrollLensHeight = 16.dp
        val SliderBlur = 8.dp
        val SliderLensHeight = 10.dp
        val SliderRefraction = 14.dp
        val SliderNominalHeight = 24.dp
        const val PlaygroundLensFraction = .1f
        const val PlaygroundRefractionFraction = .2f
        // 明暗双瓣玻璃棱：暗色克制微光、浅色借由背光冷影与柔和迎光清晰界定轮廓而不泛白边。
        val PlainHighlight get() = if (isDark) .12f else .20f
        val AmbientHighlight get() = if (isDark) .18f else .28f
    }
    object GlassTuning {
        val MaxBlur = 12.dp
        val MaxRefraction = 44.dp
        val HighlightWidth = .9.dp
        val Highlight get() = if (isDark) .20f else .30f
    }
    object BottomTabsGlass {
        const val RestLensStrength = .46f
        val SideInset = 40.dp
        val IconSize = 24.dp
        val LabelSize = 12.sp
        val LabelLineHeight = 16.sp
        val ContentGap = 2.dp
        val PressExpansion = 14.dp
        const val LensRestScale = 1f
        const val LensPressedScale = 74f / 56f
        const val VelocityDivisor = 8.5f
        const val VelocityStretchX = .72f
        const val VelocitySquashY = .24f
        const val MaxVelocityDistortion = .20f
        const val FlingProjectionSeconds = .12f
        const val VelocityResetMillis = 64L
    }
    object ScrollGlass {
        val Radius get() = if (stylePack.isSignature) Theme.Radius.Card else 32.dp
        val MinHeight = 160.dp
        val CompactHistoryHeight = 88.dp
        val PageInset = 16.dp
        val ItemSpacing = 16.dp
        val ContentPadding = 16.dp
        val PosterWidth = 80.dp
        val CompactPosterWidth = 54.dp
        val MaxEdgePull = 8.dp
        const val EdgePullGain = .16f
        const val EdgeReturnDamping = .76f
        const val EdgeReturnStiffness = 400f
        const val MinimumPull = .1f
    }
    object PlaygroundGlass {
        val MaskInset = 4.dp
        val PosterRadius get() = when (stylePack) {
            AppStylePack.JOURNAL -> 2.dp
            AppStylePack.ADMISSION -> 6.dp
            AppStylePack.DARKROOM -> 10.dp
            else -> 18.dp
        }
        val PanelRadius = 14.dp
        val PanelInset = 5.dp
        val LabelInset = 12.dp
        val LabelFade = 27.dp
        val LabelBottom = 10.dp
        val PanelRowGap = 3.dp
        val ScoreHorizontal = 6.dp
        val ScoreVertical = 3.dp
        val EnterLift = 12.dp
        const val EnterScale = .965f
        const val EnterMillis = 320
        const val PressScale = .025f
        const val TiltDegrees = 3f
        const val CameraDistance = 12f
        const val TouchRadius = 1.5f
        const val PressWash = .08f
        const val PressSpotlight = .15f
        val ScoreTint = Color(0xB30D131D)
    }
    object SliderGlass {
        val RestThumbWidth = 14.dp
        val RestThumbHeight = 14.dp
        val ThumbWidth = 40.dp
        val ThumbHeight = 24.dp
        val TrackHeight = 6.dp
        val TrackColor get() = if (isDark) Color(0xFF787880).copy(alpha = .36f) else Color(0xFF787878).copy(alpha = .20f)
        val ProgressColor get() = if (isOriginal) {
            if (isDark) Color(0xFF0091FF) else Color(0xFF0088FF)
        } else palette.accent
        const val RestScale = 1f
        const val PressedScale = 1.5f
        const val ValueDamping = 1f
        const val ValueStiffness = 1000f
        const val ValueThreshold = .001f
        const val VelocityDamping = .5f
        const val VelocityStiffness = 300f
        const val VelocityThreshold = .01f
        const val PressDamping = 1f
        const val PressStiffness = 1000f
        const val ScaleXDamping = .6f
        const val ScaleYDamping = .7f
        const val ScaleStiffness = 250f
        const val ScaleThreshold = .001f
        const val VelocityDivisor = 10f
        const val VelocityStretchX = .75f
        const val VelocitySquashY = .25f
        const val MaxVelocityDistortion = .2f
        const val MinScaleY = .8f
        const val TrackProjectionRestScaleX = 2f / 3f
        const val ReleaseSettleFraction = .025f
        const val KeyboardStep = .05f
        const val SeekAcknowledgementMillis = 1500L
        const val SeekTimeoutMillis = 2000L
    }
    object Opacity {
        const val DisabledControl = .42f
    }
    object Space {
        val None = 0.dp
        val Hairline = 1.dp
        val Tiny = 2.dp
        val StatusGap = 6.dp
        val XSmall = 4.dp
        val Small = 8.dp
        val Medium = 12.dp
        val Large = 16.dp
        val Page = 20.dp
        val XLarge = 24.dp
        val Section = 28.dp
        val XXLarge = 32.dp
        val BottomInset = 92.dp
    }
    object Radius {
        val Tag = 4.dp
        val Poster get() = when (stylePack) { AppStylePack.JOURNAL -> 2.dp; AppStylePack.ADMISSION -> 4.dp; else -> 6.dp }
        val Control = 8.dp
        val Card get() = when (stylePack) { AppStylePack.JOURNAL -> 3.dp; AppStylePack.ADMISSION -> 12.dp; else -> 20.dp }
        val Dock get() = when (stylePack) {
            AppStylePack.JOURNAL -> 5.dp
            AppStylePack.ADMISSION -> 17.dp
            else -> Pill
        }
        val Navigation = 22.dp
        val Pill = 50.dp
        val StatusBattery = 2.dp
    }
    object Size {
        val Touch = 48.dp
        val Icon = 22.dp
        // 播放/下一集图标各向中间收 6.5dp：视觉间距减半，触控区仍是 48dp。
        val PlayerIconInset = (Touch - Icon) / 4
        // 整组再左移 10.5dp，让播放图标的左留白与全屏图标的右留白一致。
        val PlayerRowShift = 10.5.dp
        val SmallIcon = 16.dp
        val Badge = 30.dp
        val PosterWidth = 74.dp
        val HistoryPoster = 86.dp
        val HistoryThumb = 112.dp
        val NavHeight = 64.dp
        val ResumeHeight = 82.dp
        val ProgressHeight = 3.dp
        val SeekHeight = 38.dp
        val PlayerSeekHeight = 38.dp
        val PlayerSeekLowerOffset = 0.dp
        val PlayerControlsRow = 40.dp
        val PlayerControlsHeight = 72.dp
        val CenterPlayButton = 54.dp
        val CenterPlayIcon = 22.dp
        val PlayerStatusHeight = 36.dp
        val StatusBatteryWidth = 24.dp
        val StatusBatteryHeight = 12.dp
        val StatusBatteryTerminal = 2.dp
        val StatusBatteryStroke = 1.dp
        val StatusBatteryInset = 2.dp
        const val PlayerTitleFraction = .42f
        val SeekThumb = 5.dp
        val Episode = 44.dp
        val PlayerPanelWidth = 280.dp
        val PlayerPanelMaxHeight = 240.dp
        val PlayerPanelHeaderHeight = 36.dp
        val PlayerChipMin = 64.dp
        const val PlayerPanelFraction = .72f
        val CoverAspect = 2f / 3f
        val VideoAspect = 16f / 9f
        val MinPortraitVideoAspect = 1f
        val Weight = 1f
        const val ImportTextLines = 5
        const val SingleLine = 1
        const val PlayerEpisodeColumns = 3
        const val NearEndOffset = 6
        const val FullFraction = 1f
        const val EmptyFraction = 0f
        const val CenterFraction = .5f
        const val FullscreenWeight = 1f
        const val Stroke = 2f
        const val IconGrid = 24f
    }
    /** 宽屏适配参数集中于此；分支只依据窗口尺寸类，不识别设备型号。 */
    object Layout {
        // 首页海报：按窗口可用宽度计算列数，150dp 步长在手机竖屏仍得到 3 列。
        val PosterColumnStep = 150.dp
        const val PosterColumnsMin = 3
        const val PosterColumnsMax = 8
        // 历史记录在宽屏下改多列，避免单条记录被拉成超宽横条。
        val HistoryCardMinWidth = 360.dp
        // 播放页横屏并排时视频区与详情区的权重。
        const val PlayerSplitMainWeight = 1.7f
        const val PlayerSplitSideWeight = 1f
        // 播放页剧集按钮参考宽度，用于按容器实际宽度计算列数。
        val EpisodeChipWidth = 80.dp
        const val EpisodeColumnsMax = 10
        // 宽屏播放器面板加宽，并多容纳一列剧集。
        val PlayerPanelWidthWide = 360.dp
        val PlayerPanelMaxHeightWide = 300.dp
        const val PlayerEpisodeColumnsWide = 4
        // 底部导航在宽屏下收敛为居中胶囊，不横跨整屏。
        val NavMaxWidth = 520.dp
        // 宽屏面板居中展示，并允许更高的内容区。
        val PanelMaxHeightWide = 760.dp
    }
    object Type {
        private val Base get() = TextStyle(fontFamily = FontFamily.SansSerif, color = Colors.Text)
        private val Heading get() = if (stylePack == AppStylePack.JOURNAL) Base.copy(fontFamily = FontFamily.Serif) else Base
        val Brand get() = Heading.copy(fontSize = 27.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
        val PageTitle get() = Heading.copy(fontSize = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.35).sp)
        val Title get() = Heading.copy(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.2).sp)
        val Section get() = Heading.copy(fontSize = 18.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.15).sp)
        val Body get() = Base.copy(fontSize = 14.sp, lineHeight = 22.sp)
        val Label get() = Base.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium)
        val NumericLabel get() = Label.copy(fontFeatureSettings = "tnum")
        val PlayerStatus get() = Base.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp, fontFeatureSettings = "tnum")
        val Caption get() = Base.copy(fontSize = 12.sp, lineHeight = 17.sp, letterSpacing = 0.15.sp)
        val NumericCaption get() = Caption.copy(fontFeatureSettings = "tnum")
        val Micro get() = Base.copy(fontSize = 11.sp, lineHeight = 15.sp, letterSpacing = 0.2.sp)
        val NumericMicro get() = Micro.copy(fontFeatureSettings = "tnum")
        val Hero get() = Heading.copy(fontSize = 32.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp)
    }
    object PanelMotion {
        val MaxWidth = 640.dp
        const val ContentReady = .995f
    }
    object Appearance {
        val PanelMaxHeight = 600.dp
        val PanelRadius = 28.dp
        val OptionHeight = 48.dp
        val BackgroundPreviewHeight = 72.dp
        val PanelScrim get() = if (isDark) Color(0x85000000) else Color(0x47000000)
        val PreviewSolidColor get() = Colors.Background
        val PreviewBlueColor get() = if (isDark) Color(0xFF304866) else Color(0xFFB5CBE4)
        val PreviewSandColor get() = if (isDark) Color(0xFF4C4135) else Color(0xFFE7D6BE)
    }
    object Background {
        val BlueBase get() = if (isDark) Color(0xFF111F32) else Color(0xFFE0EAF6)
        val BlueLight get() = if (isDark) Color(0x804C6D98) else Color(0xA3B5CEEB)
        val BlueShade get() = if (isDark) Color(0xFF0C1420) else Color(0xFFF5F8FC)
        val SandBase get() = if (isDark) Color(0xFF251F1B) else Color(0xFFF1E9DC)
        val SandLight get() = if (isDark) Color(0x736D5840) else Color(0x99DFC9AA)
        val SandShade get() = if (isDark) Color(0xFF15171D) else Color(0xFFFAF7F0)
        val ImageScrim get() = if (isDark) Color.Black else Color.White
        val ImageScrimTone get() = if (isDark) 0f else 1f
        val ImageTargetTone get() = if (isDark) .46f else .48f
        const val ImageMaxScrimAlpha = .42f
        val ImageHeaderTargetTone get() = if (isDark) .19f else .58f
        const val ImageHeaderMaxAlpha = .48f
        const val ImageHeaderMidAlpha = .35f
        const val ImageHeaderFraction = .30f
        const val ImageBrightPercentile = .85f
        const val ImageDarkPercentile = .15f
        const val ImageSampleColumns = 9
        const val ImageSampleRows = 13
        const val LightXFraction = .78f
        const val LightYFraction = .12f
        const val LightRadiusFraction = 1.05f
        const val ShadeYFraction = .92f
        const val ShadeXFraction = .16f
        const val ShadeRadiusFraction = .90f
        const val ImageMaxEdge = 2048
        const val ImageMaxPixels = 4L * 1024L * 1024L
        const val ImageSizeBucket = 64
    }
    object Motion {
        const val ButtonPressedScale = .94f
        const val ButtonPressedScaleX = 1.028f
        const val ButtonPressedScaleY = .925f
        const val ButtonSpringDamping = .56f
        const val ButtonSpringStiffness = 400f
        const val GlassReleaseMillis = 460
        const val NavigationSlideMillis = 200
        const val FadeMillis = 180
        const val PlayerPollMillis = 500L
        const val HistorySaveMillis = 5_000L
        const val ControlsHideMillis = 4_000L
        const val SearchDebounceMillis = 300L
        const val GestureFeedbackMillis = 1_000L
    }
    object IconPaths {
        val Settings = "M4 6 L20 6 M4 12 L20 12 M4 18 L20 18 M9 4 L9 8 M15 10 L15 14 M11 16 L11 20"
        val Appearance get() = if (isAnimeIcons) {
            "M4 20 L13.5 10.5 M16 4 L17.3 7.7 L21 9 L17.3 10.3 L16 14 L14.7 10.3 L11 9 L14.7 7.7 Z M7 5 L7.6 6.6 L9.2 7.2 L7.6 7.8 L7 9.4 L6.4 7.8 L4.8 7.2 L6.4 6.6 Z"
        } else "M12 3 A9 9 0 1 0 12 21 A3 3 0 0 0 15 18 C15 16 13 17 13 15 C13 13 18 15 20 12 C23 7 17 3 12 3 Z M7 9 L7 9.1 M11 6 L11 6.1 M16 7 L16 7.1 M6 14 L6 14.1"
        val Home get() = if (isAnimeIcons) {
            "M3.5 11.5 L7.5 4.5 L10.5 8 L13.5 8 L16.5 4.5 L20.5 11.5 M5.5 10.5 L5.5 19 A2 2 0 0 0 7.5 21 L16.5 21 A2 2 0 0 0 18.5 19 L18.5 10.5 M12 12.5 L13.1 15.1 L15.7 16 L13.1 16.9 L12 19.5 L10.9 16.9 L8.3 16 L10.9 15.1 Z"
        } else "M3 11 L12 3 L21 11 M5 9 L5 21 L10 21 L10 15 L14 15 L14 21 L19 21 L19 9"
        val History get() = if (isAnimeIcons) {
            "M3.5 6 L3.5 10.5 L8 10.5 M4 10.5 A8.5 8.5 0 1 1 5.5 17.5 M12 8 L13 11 L16 12 L13 13 L12 16 L11 13 L8 12 L11 11 Z"
        } else "M3 5 L3 10 L8 10 M3 10 A9 9 0 1 1 4 17 M12 7 L12 12 L16 14"
        val Library get() = if (isAnimeIcons) {
            "M4 7.5 A2 2 0 0 1 6 5.5 L10 5.5 L12 7.5 L18 7.5 A2 2 0 0 1 20 9.5 L20 17.5 A2 2 0 0 1 18 19.5 L6 19.5 A2 2 0 0 1 4 17.5 Z"
        } else "M4 6 L10 6 L12 8 L20 8 L20 19 L4 19 Z"
        val Bookmark get() = if (isAnimeIcons) {
            "M12 20.2 C12 20.2 4 15.1 4 9.2 A4.5 4.5 0 0 1 12 6.4 A4.5 4.5 0 0 1 20 9.2 C20 15.1 12 20.2 12 20.2 Z"
        } else "M6 4 L18 4 L18 21 L12 17 L6 21 Z"
        val Back = "M15 5 L8 12 L15 19"
        val Play get() = if (isAnimeIcons) {
            "M8.5 5.4 C7.4 4.8 6.5 5.3 6.5 6.6 L6.5 17.4 C6.5 18.7 7.4 19.2 8.5 18.6 L18.2 13.2 C19.3 12.6 19.3 11.4 18.2 10.8 Z"
        } else "M8 5 L19 12 L8 19 Z"
        val Next = "M5 5.5 L15 12 L5 18.5 Z M17.5 5.5 L19.5 5.5 L19.5 18.5 L17.5 18.5 Z"
        val Pause get() = if (isAnimeIcons) {
            "M8 6 A1.5 1.5 0 0 1 9.5 7.5 L9.5 16.5 A1.5 1.5 0 0 1 6.5 16.5 L6.5 7.5 A1.5 1.5 0 0 1 8 6 Z M16 6 A1.5 1.5 0 0 1 17.5 7.5 L17.5 16.5 A1.5 1.5 0 0 1 14.5 16.5 L14.5 7.5 A1.5 1.5 0 0 1 16 6 Z"
        } else "M8 5 L8 19 M16 5 L16 19"
        val ExitFullscreen get() = if (isAnimeIcons) {
            "M9 4 L9 7 A2 2 0 0 1 7 9 L4 9 M15 4 L15 7 A2 2 0 0 0 17 9 L20 9 M20 15 L17 15 A2 2 0 0 0 15 17 L15 20 M4 15 L7 15 A2 2 0 0 1 9 17 L9 20"
        } else "M9 3 L9 9 L3 9 M15 3 L15 9 L21 9 M21 15 L15 15 L15 21 M3 15 L9 15 L9 21"
        val MediaPlaceholder = "M4 6 A2 2 0 0 1 6 4 L18 4 A2 2 0 0 1 20 6 L20 18 A2 2 0 0 1 18 20 L6 20 A2 2 0 0 1 4 18 Z M4 15 L9 10.5 L13.5 15 L16.5 12.5 L20 16 M9 8.5 A1 1 0 1 0 9 8.51"
        val Danmaku = "M4 7 L15 7 M9 12 L20 12 M5 17 L13 17 M18 7 L20 7"
        val Subtitle = "M3 6 A2 2 0 0 1 5 4 L19 4 A2 2 0 0 1 21 6 L21 18 A2 2 0 0 1 19 20 L5 20 A2 2 0 0 1 3 18 Z M7 13 L12 13 M14 13 L17 13 M7 16.5 L10 16.5 M12 16.5 L17 16.5"
        val Cast = "M3 7 A2 2 0 0 1 5 5 L19 5 A2 2 0 0 1 21 7 L21 17 A2 2 0 0 1 19 19 L14 19 M3 19 A1 1 0 0 1 4 19 M3 15 A4 4 0 0 1 7 19 M3 11 A8 8 0 0 1 11 19"
        val Speed = "M12 5 A7 7 0 1 0 19 12 M12 12 L17 7 M15 4 L19 4 L19 8"
        val SkipIntro = "M4 6 L11.5 12 L4 18 Z M12.5 6 L20 12 L12.5 18 Z"
        val AudioTrack = "M9 18 A2 2 0 1 1 7 16 L9 16 L9 6 L19 4 L19 14 A2 2 0 1 1 17 12 L19 12"
        val ChargingBolt = "M13 2 L5 14 L11 14 L9 22 L19 9 L13 9 Z"
        val Search get() = if (isAnimeIcons) {
            "M10.5 3.5 A7 7 0 1 0 10.5 17.5 A7 7 0 0 0 10.5 3.5 M15.8 15.8 L21.2 21.2 M10.5 7.2 L11.4 9.6 L13.8 10.5 L11.4 11.4 L10.5 13.8 L9.6 11.4 L7.2 10.5 L9.6 9.6 Z"
        } else "M10.5 3 A7.5 7.5 0 1 0 10.5 18 A7.5 7.5 0 0 0 10.5 3 M16 16 L22 22"
        val Close = "M6 6 L18 18 M18 6 L6 18"
        val Fullscreen get() = if (isAnimeIcons) {
            "M4 9 L4 6 A2 2 0 0 1 6 4 L9 4 M15 4 L18 4 A2 2 0 0 1 20 6 L20 9 M20 15 L20 18 A2 2 0 0 1 18 20 L15 20 M9 20 L6 20 A2 2 0 0 1 4 18 L4 15"
        } else "M3 9 L3 3 L9 3 M15 3 L21 3 L21 9 M21 15 L21 21 L15 21 M9 21 L3 21 L3 15"
        val Trash = "M3 6 L21 6 M9 6 L9 3 L15 3 L15 6 M6 6 L7 21 L17 21 L18 6 M10 10 L10 17 M14 10 L14 17"
        val Chevron = "M9 6 L15 12 L9 18"
        val ChevronDown = "M6 9 L12 15 L18 9"
        val Download get() = if (isAnimeIcons) {
            "M12 4 L12 14.5 M8 11 L12 15.2 L16 11 M5 17.5 A2.5 2.5 0 0 0 7.5 20 L16.5 20 A2.5 2.5 0 0 0 19 17.5"
        } else "M12 3 L12 15 M7 10 L12 15 L17 10 M4 20 L20 20"
        val Check = "M4 12 L9 17 L20 6"
        val Lock = "M7 11 L7 7 A5 5 0 0 1 17 7 L17 11 M5 11 L19 11 L19 21 L5 21 Z M12 15 L12 17"
        val Unlock = "M7 11 L7 7 A5 5 0 0 1 16.5 5 M5 11 L19 11 L19 21 L5 21 Z M12 15 L12 17"
        val Pip get() = if (isAnimeIcons) {
            "M5 5 L19 5 A2 2 0 0 1 21 7 L21 17 A2 2 0 0 1 19 19 L5 19 A2 2 0 0 1 3 17 L3 7 A2 2 0 0 1 5 5 Z M13 11 L18 11 A1 1 0 0 1 19 12 L19 16 A1 1 0 0 1 18 17 L13 17 A1 1 0 0 1 12 16 L12 12 A1 1 0 0 1 13 11 Z"
        } else "M3 5 L21 5 L21 19 L3 19 Z M12 11 L19 11 L19 17 L12 17 Z"
        val Timer = "M12 5 A8 8 0 1 0 12 21 A8 8 0 1 0 12 5 M12 9 L12 13 L15 15 M9 2 L15 2"
        val Sort = "M8 4 L8 20 M4 8 L8 4 L12 8 M16 20 L16 4 M12 16 L16 20 L20 16"
        val AspectRatio = "M3 6 L21 6 L21 18 L3 18 Z M7 10 L7 14 L11 14 M17 14 L17 10 L13 10"
        val Refresh = "M20 12 A8 8 0 1 1 17.5 6.2 M20 4 L20 9 L15 9"
        val Volume = "M4 9 L8 9 L13 5 L13 19 L8 15 L4 15 Z M16.5 8.5 A5 5 0 0 1 16.5 15.5 M19 6 A8.5 8.5 0 0 1 19 18"
        val VolumeMute = "M4 9 L8 9 L13 5 L13 19 L8 15 L4 15 Z M16.5 9.5 L21.5 14.5 M21.5 9.5 L16.5 14.5"
        val More = "M5.5 12 L5.51 12 M12 12 L12.01 12 M18.5 12 L18.51 12"
        val Camera = "M4 8 A2 2 0 0 1 6 6 L8.5 6 L10 4 L14 4 L15.5 6 L18 6 A2 2 0 0 1 20 8 L20 18 A2 2 0 0 1 18 20 L6 20 A2 2 0 0 1 4 18 Z M12 10 A3.2 3.2 0 1 0 12 16.4 A3.2 3.2 0 1 0 12 10"
        val Brightness = "M12 8 A4 4 0 1 0 12 16 A4 4 0 1 0 12 8 M12 3 L12 5 M12 19 L12 21 M3 12 L5 12 M19 12 L21 12 M5.6 5.6 L7.1 7.1 M16.9 16.9 L18.4 18.4 M18.4 5.6 L16.9 7.1 M7.1 16.9 L5.6 18.4"
    }
}
