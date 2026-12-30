package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class ColorOs17OpticsTest {

    @Test
    fun progressiveEdgeWeight_matchesMonotonicColorOsPerceptualCurve() {
        assertEquals(0f, evaluateProgressiveEdgeWeight(0f), 1e-5f)
        assertEquals(1f, evaluateProgressiveEdgeWeight(1f), 1e-5f)
        assertEquals(0f, evaluateProgressiveEdgeWeight(-0.4f), 1e-5f)
        assertEquals(1f, evaluateProgressiveEdgeWeight(1.8f), 1e-5f)

        val samples = listOf(0f, 0.18f, 0.38f, 0.62f, 0.84f, 1f).map { evaluateProgressiveEdgeWeight(it) }
        for (i in 1 until samples.size) {
            assertTrue("Expected monotonic curve at $i: $samples", samples[i] > samples[i - 1])
        }
        // ColorOS 17 AppBarBlurParams 曲线在 0.40 处快速抬升至 >= 0.70（加速收口，杜绝边缘文字穿帮）
        assertTrue(evaluateProgressiveEdgeWeight(0.40f) >= 0.70f)
    }

    @Test
    fun topEdgeScrimProgress_rampsSmoothlyAndSaturatesAfterFirstItem() {
        assertEquals(0f, resolveTopEdgeScrimProgress(0, 0, 100f), 1e-5f)
        assertEquals(0f, resolveTopEdgeScrimProgress(0, -24, 100f), 1e-5f)
        assertEquals(0.5f, resolveTopEdgeScrimProgress(0, 50, 100f), 1e-5f)
        assertEquals(1f, resolveTopEdgeScrimProgress(0, 100, 100f), 1e-5f)
        assertEquals(1f, resolveTopEdgeScrimProgress(0, 240, 100f), 1e-5f)
        assertEquals(1f, resolveTopEdgeScrimProgress(1, 0, 100f), 1e-5f)
        assertEquals(1f, resolveTopEdgeScrimProgress(3, 12, 100f), 1e-5f)
    }

    @Test
    fun gridSpringWaveOffset_respectsDirectionRowCascadeEdgeArcAndClamp() {
        val density = 3f
        assertEquals(0f, computeGridSpringWaveOffsetPx(0f, 0, 0, 3, density), 1e-5f)
        assertEquals(0f, computeGridSpringWaveOffsetPx(Float.NaN, 0, 0, 3, density), 1e-5f)
        assertEquals(0f, computeGridSpringWaveOffsetPx(12f, 0, 0, 0, density), 1e-5f)
        assertEquals(0f, computeGridSpringWaveOffsetPx(12f, 0, 0, 3, 0f), 1e-5f)

        val topCenter = computeGridSpringWaveOffsetPx(impulsePx = 10f, itemIndex = 1, firstVisibleIndex = 0, columns = 3, density = density)
        val topEdge = computeGridSpringWaveOffsetPx(impulsePx = 10f, itemIndex = 0, firstVisibleIndex = 0, columns = 3, density = density)
        val lowerCenter = computeGridSpringWaveOffsetPx(impulsePx = 10f, itemIndex = 7, firstVisibleIndex = 0, columns = 3, density = density)
        assertTrue(topCenter > 0f)
        assertTrue("Edge column should bow slightly more than center: $topEdge vs $topCenter", topEdge > topCenter)
        assertTrue("Lower row should cascade with greater lag on downward impulse: $lowerCenter vs $topCenter", lowerCenter > topCenter)

        val upward = computeGridSpringWaveOffsetPx(impulsePx = -10f, itemIndex = 1, firstVisibleIndex = 0, columns = 3, density = density)
        assertTrue(upward < 0f)

        val maxExpected = 9.5f * density
        val clampedPos = computeGridSpringWaveOffsetPx(impulsePx = 9999f, itemIndex = 12, firstVisibleIndex = 0, columns = 3, density = density)
        val clampedNeg = computeGridSpringWaveOffsetPx(impulsePx = -9999f, itemIndex = 0, firstVisibleIndex = 0, columns = 3, density = density)
        assertEquals(maxExpected, clampedPos, 1e-4f)
        assertEquals(-maxExpected, clampedNeg, 1e-4f)
        assertTrue(abs(clampedPos) <= maxExpected + 1e-4f)
    }

    @Test
    fun colorOs17AgslShaders_declareCorePrimitivesAndEntryPoints() {
        assertTrue(COLOROS_G2_MATH_AGSL.contains("float coSdG2RoundedRect("))
        assertTrue(COLOROS_G2_MATH_AGSL.contains("float2 coGradSdG2RoundedRect("))
        assertTrue(COLOROS_G2_MATH_AGSL.contains("float coSdSmoothCapsule("))
        assertTrue(COLOROS_G2_MATH_AGSL.contains("float coDither("))
        assertTrue(COLOROS_G2_MATH_AGSL.contains("float coSoftLight("))

        assertTrue(COLOROS_SHADOW_EDGE_INNER_SHADER.contains("half4 main(float2"))
        assertTrue(COLOROS_SHADOW_EDGE_INNER_SHADER.contains("u_shadowColorAndAlpha"))
        assertTrue(COLOROS_TOUCH_SPOTLIGHT_SHADER.contains("half4 main(float2"))
        assertTrue(COLOROS_TOUCH_SPOTLIGHT_SHADER.contains("u_lightingParams"))
        assertTrue(COLOROS_CONIC_LIGHT_SHADER.contains("half4 main(float2"))
        assertTrue(COLOROS_CONIC_LIGHT_SHADER.contains("coConicBloom("))
    }
}
