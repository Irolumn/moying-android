package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class GlassTuningAndMotionTest {

    @Test
    fun glassTuning_opacityAndTintDecreaseMonotonicallyWithTransparency() {
        val frosted = GlassTuning(transparency = 0.2f)
        val balanced = GlassTuning.Default
        val crystal = GlassTuning(transparency = 0.95f)

        assertTrue(frosted.tintStrength > balanced.tintStrength)
        assertTrue(balanced.tintStrength > crystal.tintStrength)
        assertTrue(frosted.translucentOpacity > balanced.translucentOpacity)
        assertTrue(balanced.translucentOpacity > crystal.translucentOpacity)
    }

    @Test
    fun glassArea_posterInheritsZeroBlurWhileOthersKeepGlobalBlur() {
        val global = GlassTuning(transparency = 0.70f, blur = 0.45f, refraction = 0.80f)
        val poster = GlassArea.POSTER.inheritedTuning(global)
        val panels = GlassArea.PANELS.inheritedTuning(global)

        assertEquals(0f, poster.blur, 1e-6f)
        assertEquals(global.refraction, poster.refraction, 1e-6f)
        assertEquals(global, panels)
    }

    @Test
    fun jellyPressTier_respectsStrictThreeTierHierarchy() {
        assertTrue(JellyPressTier.FULL.swellX > JellyPressTier.COMPACT_FULL.swellX)
        assertTrue(JellyPressTier.COMPACT_FULL.swellX > JellyPressTier.LIGHT.swellX)
        assertTrue(JellyPressTier.FULL.maxTranslationDp > JellyPressTier.COMPACT_FULL.maxTranslationDp)
        assertTrue(JellyPressTier.COMPACT_FULL.maxTranslationDp > JellyPressTier.LIGHT.maxTranslationDp)
        assertTrue(JellyPressTier.FULL.directionalStretch)
        assertTrue(JellyPressTier.COMPACT_FULL.directionalStretch)
        assertFalse(JellyPressTier.LIGHT.directionalStretch)
        assertFalse(JellyPressTier.LIGHT.asyncRebound)
    }

    @Test
    fun appleMotion_rubberBandIsSymmetricAndBounded() {
        val dim = 200f
        assertEquals(0f, AppleMotion.rubberBand(0f, dim), 1e-6f)
        val pos = AppleMotion.rubberBand(80f, dim)
        val neg = AppleMotion.rubberBand(-80f, dim)
        assertEquals(pos, -neg, 1e-5f)
        assertTrue(pos > 0f && pos < dim)
        assertTrue(abs(AppleMotion.rubberBand(10_000f, dim)) < dim)
    }

    @Test
    fun opticalTintAlpha_staysCrystalClearAtDefaultAndMonotonicWithTransparency() {
        val clear = GlassTuning(transparency = 0.91f)
        val balanced = GlassTuning.Default
        val frosted = GlassTuning(transparency = 0.24f)

        val controlClear = opticalTintAlpha(CatalogGlassStyle.OSHIN_CONTROL, clear)
        val controlDefault = opticalTintAlpha(CatalogGlassStyle.OSHIN_CONTROL, balanced)
        val controlFrosted = opticalTintAlpha(CatalogGlassStyle.OSHIN_CONTROL, frosted)
        assertTrue(controlClear < controlDefault)
        assertTrue(controlDefault < controlFrosted)
        // 默认通透档位必须保持晶莹水感，不可过重糊底
        assertTrue(controlDefault < 0.14f)
        assertTrue(opticalTintAlpha(CatalogGlassStyle.SCROLL, balanced) < 0.16f)
        // 面板展开过渡起点必须严格对齐 SCROLL，避免液态变形交接跳色
        assertEquals(
            opticalTintAlpha(CatalogGlassStyle.SCROLL, balanced),
            opticalTintAlpha(CatalogGlassStyle.OSHIN_PANEL, balanced, panelExpansion = 0f),
            1e-6f,
        )
        assertTrue(
            opticalTintAlpha(CatalogGlassStyle.OSHIN_PANEL, balanced, panelExpansion = 1f) >
                opticalTintAlpha(CatalogGlassStyle.OSHIN_PANEL, balanced, panelExpansion = 0f),
        )
    }

    @Test
    fun defaultGlassBlur_staysCrispAndFullNativeSampleScale() {
        val balanced = GlassTuning.Default
        val controlBlur = catalogBlurRadius(CatalogGlassStyle.OSHIN_CONTROL, 0f, balanced)
        val navBlur = catalogBlurRadius(CatalogGlassStyle.BOTTOM_TABS, 0f, balanced)
        val scrollBlur = catalogBlurRadius(CatalogGlassStyle.SCROLL, 0f, balanced)
        val panelBlur = catalogBlurRadius(CatalogGlassStyle.OSHIN_PANEL, 0f, balanced, panelExpansion = 1f)

        assertTrue(controlBlur <= 1.0f)
        assertTrue(navBlur <= 1.5f)
        assertTrue(scrollBlur <= 1.8f)
        assertTrue(panelBlur <= 4.0f)
        assertEquals(1f, glassSampleScale(navBlur), 1e-6f)
        assertEquals(1f, glassSampleScale(scrollBlur), 1e-6f)
        assertEquals(1f, glassSampleScale(panelBlur), 1e-6f)
        // 仅在重度雾面模糊时才启用 0.5x 降采样
        assertEquals(0.5f, glassSampleScale(8f), 1e-6f)
    }

    @Test
    fun posterShimmerAndPaginationSkeletons_alignPhaseAndCompleteGridRows() {
        assertEquals(0, posterShimmerInitialOffsetMillis(0L, 1250))
        assertEquals(250, posterShimmerInitialOffsetMillis(1500L, 1250))
        assertEquals(1000, posterShimmerInitialOffsetMillis(-250L, 1250))
        assertEquals(0, posterShimmerInitialOffsetMillis(500L, 0))

        // 无论当前列表条数是否整除列数，续页骨架都补齐末行并再铺满一整行
        assertEquals(3, paginationSkeletonCount(itemCount = 18, columns = 3))
        assertEquals(5, paginationSkeletonCount(itemCount = 19, columns = 3))
        assertEquals(4, paginationSkeletonCount(itemCount = 20, columns = 3))
        assertEquals(5, paginationSkeletonCount(itemCount = 20, columns = 5))
        assertEquals(8, paginationSkeletonCount(itemCount = 22, columns = 5))
        assertEquals(0, paginationSkeletonCount(itemCount = 10, columns = 0))
    }
}
