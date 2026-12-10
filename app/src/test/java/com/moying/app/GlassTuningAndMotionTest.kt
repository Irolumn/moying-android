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
}
