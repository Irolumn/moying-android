package com.moying.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MomoPetTest {
    @Test fun animationFramesAreDistinctAndKeepTransparentCorners() {
        val frames = PetPose.entries.map { petPixels(it, mirror = false) }
        assertEquals(frames.size, frames.map { it.contentHashCode() }.distinct().size)
        for (pixels in frames) {
            assertEquals(32 * 32, pixels.size)
            assertTrue(intArrayOf(0, 31, 992, 1023).all { pixels[it] == 0 })
        }
    }

    @Test fun switchingEdgesTurnsTheFaceButKeepsThePlaybackBadgeReadable() {
        val right = petPixels(PetPose.GAZE, mirror = false)
        val left = petPixels(PetPose.GAZE, mirror = true)
        fun row(pixels: IntArray, y: Int) = pixels.copyOfRange(y * 32, (y + 1) * 32)
        assertArrayEquals(row(right, 15).reversedArray(), row(left, 15))
        assertArrayEquals(row(right, 24).copyOfRange(13, 18), row(left, 24).copyOfRange(13, 18))
    }
}
