package com.moying.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidGlassOpticsTest {

    @Test
    fun hollowShadowLayout_handlesPositiveNegativeAndZeroOffsetsSymmetrically() {
        val pos = computeHollowShadowLayout(width = 100f, height = 40f, radiusPx = 12f, offsetX = 4f, offsetY = 6f)
        val neg = computeHollowShadowLayout(width = 100f, height = 40f, radiusPx = 12f, offsetX = -4f, offsetY = -6f)
        assertEquals(pos, neg)
        assertEquals(28f, pos.padX, 1e-5f)
        assertEquals(30f, pos.padY, 1e-5f)
        assertEquals(156, pos.layerWidth)
        assertEquals(100, pos.layerHeight)

        val degenerate = computeHollowShadowLayout(width = 0f, height = 0f, radiusPx = -5f, offsetX = 0f, offsetY = 0f)
        assertEquals(0f, degenerate.padX, 1e-5f)
        assertEquals(0f, degenerate.padY, 1e-5f)
        assertEquals(1, degenerate.layerWidth)
        assertEquals(1, degenerate.layerHeight)
    }

    @Test
    fun defaultLiquidGlassShadow_matchesStyleHierarchyAndThemeContrast() {
        assertNull(defaultLiquidGlassShadow(CatalogGlassStyle.OSHIN_POSTER, isDark = false))
        assertNull(defaultLiquidGlassShadow(CatalogGlassStyle.SLIDER_TRACK, isDark = true))
        assertNull(defaultLiquidGlassShadow(CatalogGlassStyle.PLAYGROUND, isDark = false))

        val controlLight = requireNotNull(defaultLiquidGlassShadow(CatalogGlassStyle.OSHIN_CONTROL, isDark = false))
        val controlDark = requireNotNull(defaultLiquidGlassShadow(CatalogGlassStyle.OSHIN_CONTROL, isDark = true))
        val panelLight = requireNotNull(defaultLiquidGlassShadow(CatalogGlassStyle.OSHIN_PANEL, isDark = false))
        assertTrue(controlDark.color.alpha > controlLight.color.alpha)
        assertTrue(panelLight.radius > controlLight.radius)
    }

    @Test
    fun defaultLiquidGlassInnerShadow_supportsLightModeBoundaryClarity() {
        assertNotNull(defaultLiquidGlassInnerShadow(CatalogGlassStyle.OSHIN_CONTROL, isDark = false))
        assertNotNull(defaultLiquidGlassInnerShadow(CatalogGlassStyle.SCROLL, isDark = false))
        assertNotNull(defaultLiquidGlassInnerShadow(CatalogGlassStyle.OSHIN_PANEL, isDark = false))
        assertNull(defaultLiquidGlassInnerShadow(CatalogGlassStyle.OSHIN_CONTROL, isDark = true))
        assertNull(defaultLiquidGlassInnerShadow(CatalogGlassStyle.OSHIN_POSTER, isDark = false))
    }

    @Test
    fun defaultLiquidGlassHighlight_selectsPlusInDarkAndAmbientInLightAndRespectsZeroTuning() {
        val lightDir = Offset(Theme.NavGlass.LightX, Theme.NavGlass.LightY)
        val darkHighlight = requireNotNull(
            defaultLiquidGlassHighlight(CatalogGlassStyle.OSHIN_CONTROL, isDark = true, GlassTuning.Default, lightDir),
        )
        assertEquals(LiquidGlassHighlightMode.DEFAULT_PLUS, darkHighlight.mode)
        assertEquals(BlendMode.Plus, darkHighlight.blendMode)

        val lightHighlight = requireNotNull(
            defaultLiquidGlassHighlight(CatalogGlassStyle.OSHIN_CONTROL, isDark = false, GlassTuning.Default, lightDir),
        )
        assertEquals(LiquidGlassHighlightMode.AMBIENT, lightHighlight.mode)

        val disabled = defaultLiquidGlassHighlight(
            CatalogGlassStyle.OSHIN_CONTROL,
            isDark = false,
            GlassTuning.Default.copy(highlight = 0f),
            lightDir,
        )
        assertNull(disabled)
        assertNull(defaultLiquidGlassHighlight(CatalogGlassStyle.OSHIN_POSTER, isDark = false, GlassTuning.Default, lightDir))
    }

    @Test
    fun liquidToggleMath_clampsFractionsAndBoundsVelocityDeformation() {
        assertEquals(0.5f, toggleDragFraction(0f, dragDeltaPx = 9f, dragWidthPx = 18f, isLtr = true), 1e-5f)
        assertEquals(0.5f, toggleDragFraction(1f, dragDeltaPx = 9f, dragWidthPx = 18f, isLtr = false), 1e-5f)
        assertEquals(1f, toggleDragFraction(0.8f, dragDeltaPx = 40f, dragWidthPx = 18f, isLtr = true), 1e-5f)
        assertEquals(0f, toggleDragFraction(0.2f, dragDeltaPx = -40f, dragWidthPx = 18f, isLtr = true), 1e-5f)
        assertEquals(0.4f, toggleDragFraction(0.4f, dragDeltaPx = Float.NaN, dragWidthPx = 18f, isLtr = true), 1e-5f)
        assertEquals(0.4f, toggleDragFraction(0.4f, dragDeltaPx = 5f, dragWidthPx = 0f, isLtr = true), 1e-5f)

        assertFalse(toggleCommitChecked(0.49f))
        assertTrue(toggleCommitChecked(0.50f))
        assertTrue(toggleCommitChecked(1.0f))

        val fastX = toggleThumbVelocityScaleX(1.38f, 100f)
        val fastY = toggleThumbVelocityScaleY(1.38f, 100f)
        assertTrue(fastX > 1.38f && fastX <= 1.75f)
        assertTrue(fastY < 1.38f && fastY >= 0.78f)
    }

    @Test
    fun performanceModeAndLightDeadband_reduceOffscreenLayersAndIgnoreMicroJitter() {
        val base = Offset(0.707f, 0.707f)
        assertFalse(highlightLightChanged(base, Offset(0.709f, 0.706f)))
        assertTrue(highlightLightChanged(base, Offset(0.720f, 0.707f)))

        assertNull(defaultLiquidGlassShadow(CatalogGlassStyle.SLIDER_THUMB, isDark = false, lowPower = true))
        val standardScroll = requireNotNull(defaultLiquidGlassShadow(CatalogGlassStyle.SCROLL, isDark = false, lowPower = false))
        val lowPowerScroll = requireNotNull(defaultLiquidGlassShadow(CatalogGlassStyle.SCROLL, isDark = false, lowPower = true))
        assertTrue(lowPowerScroll.radius < standardScroll.radius)

        assertNull(defaultLiquidGlassInnerShadow(CatalogGlassStyle.OSHIN_CONTROL, isDark = false, lowPower = true))
        assertNull(defaultLiquidGlassHighlight(CatalogGlassStyle.OSHIN_CONTROL, isDark = false, GlassTuning.Default, base, lowPower = true))
    }
}
