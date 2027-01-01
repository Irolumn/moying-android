package com.moying.app

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MomoPetTest {
    @Test fun petClearsSearchAndRefreshActionsThenReturnsToDraggedPosition() {
        val controls = PetControls()
        controls.origin = Offset(4f, 90f)
        val preferred = Offset(300f, 112f)
        fun place() = controls.restingSpot(preferred, 300f, 600f, 84f)
        controls.update("search", Rect(270f, 220f, 388f, 266f))
        assertEquals(Offset(300f, 180f), place())
        controls.update("refresh", Rect(255f, 272f, 388f, 328f))
        assertEquals(Offset(300f, 42f), place())
        controls.update("search", null)
        controls.update("refresh", null)
        assertEquals(preferred, place())
    }

    @Test fun petSwitchesSidesOrYieldsBothEdgesOnCrowdedScreens() {
        val right = Rect(290f, 0f, 384f, 200f)
        val left = Rect(0f, 0f, 90f, 200f)
        val preferred = Offset(300f, 35f)
        assertEquals(Offset(0f, 35f), petRestingSpot(preferred, 300f, 100f, 84f, listOf(right)))
        assertEquals(null, petRestingSpot(preferred, 300f, 100f, 84f, listOf(right, left)))
    }

    @Test fun animationFramesAreDistinctAndKeepTransparentCorners() {
        val frames = PetPose.entries.map { petPixels(it, mirror = false) }
        assertEquals(frames.size, frames.map { it.contentHashCode() }.distinct().size)
        val n = PET_SPRITE_SIZE
        val corners = intArrayOf(0, n - 1, n * (n - 1), n * n - 1)
        for (pixels in frames) {
            assertEquals(n * n, pixels.size)
            assertTrue(corners.all { pixels[it] == 0 })
        }
    }

    @Test fun switchingEdgesMirrorsFallbackSpriteCleanly() {
        val right = petPixels(PetPose.GAZE, mirror = false)
        val left = petPixels(PetPose.GAZE, mirror = true)
        val n = PET_SPRITE_SIZE
        fun row(pixels: IntArray, y: Int) = pixels.copyOfRange(y * n, (y + 1) * n)
        assertArrayEquals(row(right, 16).reversedArray(), row(left, 16))
        assertArrayEquals(row(right, 35).reversedArray(), row(left, 35))
    }

    @Test fun bundledMeowaLosslessSpriteSheetsAndAvatarsArePresentAndValid() {
        val assetsRoot = sequenceOf(
            File("src/main/assets"),
            File("app/src/main/assets"),
        ).firstOrNull { it.isDirectory }
        assertTrue("Expected Android assets directory", assetsRoot != null)
        val paths = MomoPetAction.entries.map { it.assetPath } + MOMO_AVATARS_ASSET_PATH
        for (rel in paths) {
            val file = File(assetsRoot!!, rel)
            assertTrue("Missing bundled Momo sprite asset: $rel", file.isFile && file.length() > 1024)
            val header = file.inputStream().use { s -> ByteArray(12).also { s.read(it) } }
            val riff = String(header, 0, 4, Charsets.US_ASCII)
            val webp = String(header, 8, 4, Charsets.US_ASCII)
            assertEquals("RIFF", riff)
            assertEquals("WEBP", webp)
        }
        assertTrue("Idle routine should cycle through idle, wave and popcorn",
            momoIdleRoutine.map { it.first }.toSet().containsAll(
                setOf(MomoPetAction.IDLE, MomoPetAction.WAVE, MomoPetAction.POPCORN),
            ),
        )
    }

    @Test fun scrollingOrBusyPausesAutonomousStrollWithoutUnmountingPet() {
        assertTrue(shouldPauseMomoAutonomousBehavior(isBusy = true, windowFocused = true, moving = false, landingActive = false, pressed = false))
        assertTrue(shouldPauseMomoAutonomousBehavior(isBusy = false, windowFocused = false, moving = false, landingActive = false, pressed = false))
        assertTrue(shouldPauseMomoAutonomousBehavior(isBusy = false, windowFocused = true, moving = true, landingActive = false, pressed = false))
        assertTrue(shouldPauseMomoAutonomousBehavior(isBusy = false, windowFocused = true, moving = false, landingActive = true, pressed = false))
        assertTrue(shouldPauseMomoAutonomousBehavior(isBusy = false, windowFocused = true, moving = false, landingActive = false, pressed = true))
        assertFalse(shouldPauseMomoAutonomousBehavior(isBusy = false, windowFocused = true, moving = false, landingActive = false, pressed = false))
    }
}
