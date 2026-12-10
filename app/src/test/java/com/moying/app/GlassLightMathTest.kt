package com.moying.app

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class GlassLightMathTest {

    @Test
    fun fixedLightDirection_handlesNormalAndNonFiniteAngles() {
        val right = glassLightDirection(0f)
        assertEquals(1f, right.x, 1e-4f)
        assertEquals(0f, right.y, 1e-4f)

        val down = glassLightDirection(90f)
        assertEquals(0f, down.x, 1e-4f)
        assertEquals(1f, down.y, 1e-4f)

        val fallbackNan = glassLightDirection(Float.NaN)
        val fallbackInf = glassLightDirection(Float.POSITIVE_INFINITY)
        assertEquals(Theme.NavGlass.LightX, fallbackNan.x, 1e-4f)
        assertEquals(Theme.NavGlass.LightY, fallbackNan.y, 1e-4f)
        assertEquals(Theme.NavGlass.LightX, fallbackInf.x, 1e-4f)
        assertEquals(Theme.NavGlass.LightY, fallbackInf.y, 1e-4f)
    }

    @Test
    fun projectTiltVectorToLight_isContinuousAcrossZeroWithoutFlipJump() {
        // 模拟手机沿基准光反方向缓慢穿过平放过零点：相邻微小步长下输出向量必须连续、绝无 180° 瞬移。
        var prev = projectTiltVectorToLight(Offset(-1.0f, -1.0f))
        val steps = 40
        for (i in 1..steps) {
            val t = -1.0f + 2.0f * (i.toFloat() / steps)
            val current = projectTiltVectorToLight(Offset(t, t))
            val delta = hypot((current.x - prev.x).toDouble(), (current.y - prev.y).toDouble())
            assertTrue("Detected light jump delta=$delta at t=$t", delta < 0.12)
            assertTrue("Projected light length must stay < 1.0", hypot(current.x.toDouble(), current.y.toDouble()) < 1.0)
            prev = current
        }
    }

    @Test
    fun projectTiltVectorToLight_zeroInputProducesZeroWithoutNaN() {
        val center = projectTiltVectorToLight(Offset.Zero)
        assertEquals(0f, center.x, 1e-6f)
        assertEquals(0f, center.y, 1e-6f)
        assertTrue(center.x.isFinite() && center.y.isFinite())
    }
}
