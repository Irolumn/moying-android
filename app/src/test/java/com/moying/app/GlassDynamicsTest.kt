package com.moying.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassDynamicsTest {
    @Test fun movingLensStretchesBrakesAndComesToRestInBothDirections() {
        for (hz in listOf(30, 60, 90, 120)) for (direction in listOf(-1, 1)) {
            val start = if (direction > 0) 0f else 2f
            val spring = DockStrain(start)
            val dt = 1f / hz
            var peak = 0f
            var brake = 0f
            for (i in 1..hz * 2) {
                spring.step(start + direction * minOf(2f, i * 10f * dt), dt)
                assertTrue(spring.value in -.10f.. .16f)
                peak = maxOf(spring.value, peak)
                brake = minOf(spring.value, brake)
            }
            assertTrue(peak > .10f)
            assertTrue(brake < -.02f)
            assertFalse(spring.step(start + direction * 2f, dt))
            assertEquals(0f, spring.value, 0f)
        }
    }

    @Test fun interruptedAndReversedDragSettlesWithoutRunningAnIdleTicker() {
        val spring = DockStrain(0f)
        assertFalse(spring.step(0f, .016f))
        repeat(8) {
            spring.step(2f, .016f)
            spring.step(0f, .23f)
        }
        repeat(120) { spring.step(0f, .016f) }
        assertFalse(spring.step(0f, .016f))
        assertEquals(0f, spring.value, 0f)
    }

    @Test fun anchorAndLightAreNeutralAtEndpointsAndOutsideTheSpringRange() {
        for (endpoint in listOf(-.2f, 0f, 1f, 1.2f)) {
            assertEquals(0f, panelDropPulse(endpoint), 0f)
            assertEquals(0f, releaseGlow(endpoint), 0f)
        }
        assertEquals(1f, panelDropPulse(.26f), .0001f)
        assertEquals(0f, panelDropPulse(.8f), 0f)
        assertTrue(releaseGlow(.15f) > .5f)
        assertTrue(releaseGlow(.5f) < releaseGlow(.15f))
    }

    @Test fun presetsRespectPreviousPowerModeAndRetainIndependentCustomSettings() {
        assertEquals(GlassQuality.STANDARD, GlassQuality.restore(null, true))
        assertEquals(GlassQuality.ULTRA, GlassQuality.restore(null, false))
        assertEquals(GlassQuality.STANDARD, GlassQuality.restore("unknown", true))
        val options = GlassFeatures(true, true, false, false)
        val standard = GlassQuality.STANDARD.resolve(options)
        assertTrue(standard.lowPower && !standard.textLens && !standard.joinButtons)
        assertEquals(GlassFeatures(), GlassQuality.ULTRA.resolve(options))
        assertEquals(options, GlassQuality.restore("custom", true).resolve(options))
    }
}
