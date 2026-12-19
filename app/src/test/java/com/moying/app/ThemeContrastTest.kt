package com.moying.app

import androidx.compose.ui.graphics.Color
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeContrastTest {
    @After fun reset() = Theme.applyAppearance(true, AppStylePack.ORIGINAL)

    @Test fun solidThemeSurfacesAndActionLabelsMeetBodyTextContrast() {
        for (pack in AppStylePack.entries.filterNot { it == AppStylePack.CINEMA }) {
            for (dark in listOf(false, true)) {
                for (minute in if (pack == AppStylePack.TIME) 0 until 1440 step 15 else 0..0) {
                    Theme.applyAppearance(dark, pack, minuteOfDay = minute)
                    with(Theme.Colors) {
                        for (base in listOf(Background, Surface, Elevated)) {
                            for (ink in listOf(Text, Secondary, Muted, Accent)) {
                                val ratio = ThemeContrast.ratio(ink, base)
                                assertTrue("$pack $dark $minute $ink on $base = $ratio", ratio >= 4.5f)
                            }
                        }
                        assertTrue(ThemeContrast.ratio(OnAccent, Accent) >= 4.5f)
                        assertTrue(ThemeContrast.ratio(OnDanger, Danger) >= 4.5f)
                    }
                }
            }
        }
    }

    @Test fun posterColorsAndMidtonesChooseLegibleInk() {
        for (fill in (0..255).map { Color(it, it, it) } + listOf(Color.Yellow, Color.Blue, Color.Red)) {
            assertTrue(ThemeContrast.ratio(fill, ThemeContrast.foreground(fill)) >= 4.5f)
        }
        assertEquals(Color.Cyan, ThemeContrast.readable(Color.Cyan, Color.Black, Color.Black, Color.Black))
    }
}
