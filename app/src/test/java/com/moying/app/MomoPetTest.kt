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
        assertEquals(15, MomoPetAction.entries.size)
        assertEquals(paths.size, paths.distinct().size)
    }

    @Test fun scrollingOrBusyPausesAutonomousStrollWithoutUnmountingPet() {
        assertTrue(shouldPauseMomoAutonomousBehavior(isBusy = true, windowFocused = true, moving = false, landingActive = false, pressed = false))
        assertTrue(shouldPauseMomoAutonomousBehavior(isBusy = false, windowFocused = false, moving = false, landingActive = false, pressed = false))
        assertTrue(shouldPauseMomoAutonomousBehavior(isBusy = false, windowFocused = true, moving = true, landingActive = false, pressed = false))
        assertTrue(shouldPauseMomoAutonomousBehavior(isBusy = false, windowFocused = true, moving = false, landingActive = true, pressed = false))
        assertTrue(shouldPauseMomoAutonomousBehavior(isBusy = false, windowFocused = true, moving = false, landingActive = false, pressed = true))
        assertFalse(shouldPauseMomoAutonomousBehavior(isBusy = false, windowFocused = true, moving = false, landingActive = false, pressed = false))
    }

    @Test fun jumpArcStartsAndLandsExactlyOnTargetLedgesWhileRespectingSafeTop() {
        val from = Offset(140f, 820f)
        val to = Offset(620f, 360f)
        val safeTop = 120f
        val sprite = 210f
        val start = evaluateMomoJumpArc(from, to, 0f, safeTop, sprite)
        val end = evaluateMomoJumpArc(from, to, 1f, safeTop, sprite)
        val mid = evaluateMomoJumpArc(from, to, 0.45f, safeTop, sprite)
        assertEquals(from.x, start.x, 0.01f)
        assertEquals(from.y, start.y, 0.01f)
        assertEquals(to.x, end.x, 0.01f)
        assertEquals(to.y, end.y, 0.01f)
        assertTrue("Mid-flight apex should arc higher than the destination ledge", mid.y < to.y)
        assertTrue("Apex must not crash past safeTop", mid.y >= safeTop + sprite * 0.60f)
    }

    @Test fun ledgeClipGuardPeekEligibilityDropAndSafeRetreatBehaveStrictly() {
        val safeViewport = Rect(0f, 140f, 1080f, 2240f)
        val sprite = 210f
        val heroLedge = MomoLedgeSnapshot(
            id = "home-spotlight",
            pageId = MOMO_PAGE_HOME,
            kind = MomoLedgeKind.HERO_CARD,
            unclippedBounds = Rect(48f, 520f, 1032f, 1080f),
            visibleBounds = Rect(48f, 520f, 1032f, 1080f),
            cornerRadiusPx = 48f,
            allowPeekBehind = true,
            isFixed = false,
            label = "本周精选",
        )
        val clippedHero = heroLedge.copy(
            unclippedBounds = Rect(48f, 80f, 1032f, 640f),
            visibleBounds = Rect(48f, 140f, 1032f, 640f),
        )
        val dockLedge = MomoLedgeSnapshot(
            id = "global-dock",
            pageId = MOMO_PAGE_GLOBAL,
            kind = MomoLedgeKind.DOCK,
            unclippedBounds = Rect(120f, 2060f, 960f, 2210f),
            visibleBounds = Rect(120f, 2060f, 960f, 2210f),
            cornerRadiusPx = 72f,
            allowPeekBehind = false,
            isFixed = true,
            label = "底部导航栏",
        )
        // Unclipped opaque hero card allows both standing and behind-card peek; top-clipped card rejects both.
        assertTrue(heroLedge.isTopExposed)
        assertTrue(heroLedge.canPeekBehind(sprite))
        assertFalse(clippedHero.isTopExposed)
        assertFalse(clippedHero.canPeekBehind(sprite))
        // Liquid glass dock allows standing/sitting but strictly forbids behind-card peek.
        assertTrue(dockLedge.isTopExposed)
        assertFalse(dockLedge.canPeekBehind(sprite))
        // Patrol range stays strictly inside flat top edges (inset by rounded corners & foot width).
        val patrol = requireNotNull(momoPatrolRange(heroLedge, safeViewport, sprite))
        assertTrue(patrol.start >= heroLedge.flatLeft && patrol.endInclusive <= heroLedge.flatRight)
        // Dropping directly above hero card snaps cleanly onto hero card; dropping far away returns null.
        val dropHit = pickMomoDropTarget(Offset(540f, 430f), listOf(heroLedge, dockLedge), safeViewport, sprite)
        assertEquals("home-spotlight", dropHit?.first?.id)
        val dropMiss = pickMomoDropTarget(Offset(540f, 1500f), listOf(heroLedge, dockLedge), safeViewport, sprite)
        assertEquals(null, dropMiss)
        // Emergency retreat prefers fixed dock when scrolled card leaves viewport.
        val retreat = pickMomoSafeRetreatLedge("home-spotlight", Offset(540f, 180f), listOf(heroLedge, dockLedge), safeViewport, sprite)
        assertEquals("global-dock", retreat?.first?.id)
        // Dual activity presets parse and keep LIVELY faster than RELAXED.
        assertEquals(MomoActivityLevel.RELAXED, MomoActivityLevel.fromKey(null))
        assertEquals(MomoActivityLevel.LIVELY, MomoActivityLevel.fromKey("lively"))
        assertTrue(MomoActivityLevel.LIVELY.idleCooldownRangeMs.last < MomoActivityLevel.RELAXED.idleCooldownRangeMs.first)
    }

    @Test fun soulfulnessClockPokeShakeAffinityEmotesAndSfxAssetsAreValid() {
        // Bio-clock boundaries
        assertEquals(MomoTimeMood.LATE_NIGHT, momoTimeMoodAt(23, 45))
        assertEquals(MomoTimeMood.LATE_NIGHT, momoTimeMoodAt(2, 10))
        assertEquals(MomoTimeMood.MORNING, momoTimeMoodAt(8, 30))
        assertEquals(MomoTimeMood.MEALTIME, momoTimeMoodAt(12, 15))
        assertEquals(MomoTimeMood.MEALTIME, momoTimeMoodAt(18, 40))
        assertEquals(MomoTimeMood.DAYTIME, momoTimeMoodAt(15, 0))
        assertTrue(MomoTimeMood.LATE_NIGHT.intervalMultiplier > 1.4f)

        // Poke state machine: 1st wave -> 2nd sparkle -> 3rd pout & hide
        val poker = MomoPokeTracker(burstWindowMs = 10_000L)
        assertEquals(MomoPokeReaction.HAPPY_WAVE, poker.registerPoke(1_000L))
        assertEquals(MomoPokeReaction.PLAYFUL_SPARKLE, poker.registerPoke(4_000L))
        assertEquals(MomoPokeReaction.POUT_AND_HIDE, poker.registerPoke(7_000L))
        assertEquals(MomoPokeReaction.HAPPY_WAVE, poker.registerPoke(8_000L))

        // Drag shake detector: 3 rapid reversals trigger dizzy; single direction does not
        val shaker = MomoDragShakeDetector()
        assertFalse(shaker.onDragDelta(32f, 100L))
        assertFalse(shaker.onDragDelta(32f, 160L))
        assertFalse(shaker.onDragDelta(-34f, 240L))
        assertFalse(shaker.onDragDelta(34f, 340L))
        assertTrue(shaker.onDragDelta(-34f, 440L))
        assertTrue(shaker.dizzyTriggered)

        // Reunion guard (48h)
        assertFalse(shouldTriggerMomoReunion(0L, 10_000_000_000L))
        assertFalse(shouldTriggerMomoReunion(1_000L, 1_000L + 12 * 3_600_000L))
        assertTrue(shouldTriggerMomoReunion(1_000L, 1_000L + MOMO_REUNION_THRESHOLD_MS))

        // Familiar film affinity + tap-to-ledge lookup
        val favLedge = MomoLedgeSnapshot(
            id = "home-spotlight",
            pageId = MOMO_PAGE_HOME,
            kind = MomoLedgeKind.HERO_CARD,
            unclippedBounds = Rect(40f, 300f, 1040f, 820f),
            visibleBounds = Rect(40f, 300f, 1040f, 820f),
            cornerRadiusPx = 40f,
            allowPeekBehind = true,
            isFixed = false,
            label = "大王别慌张",
            movieId = "m-fav",
            movieTitle = "大王别慌张",
            movieGenres = "喜剧/古装",
        )
        val suspenseLedge = favLedge.copy(id = "home-resume-hero", movieId = "m-other", movieTitle = "无证之罪", movieGenres = "悬疑/犯罪")
        assertEquals(MomoFilmAffinity.FAVORITE, momoRecognizeLedgeAffinity(favLedge, setOf("m-fav"), emptySet(), ""))
        assertEquals(MomoFilmAffinity.MEMORY_DISCUSSED, momoRecognizeLedgeAffinity(favLedge, emptySet(), emptySet(), "很喜欢大王别慌张"))
        assertEquals(MomoFilmAffinity.SUSPENSE_GENRE, momoRecognizeLedgeAffinity(suspenseLedge, emptySet(), emptySet(), ""))
        val hit = findMomoLedgeForPoint(Offset(500f, 520f), listOf(favLedge), Rect(0f, 120f, 1080f, 2240f), 210f)
        assertEquals("home-spotlight", hit?.first?.id)

        // All 11 pixel micro-emotes are non-empty and visually distinct
        val emoteMaps = MomoEmote.entries.map { momoEmotePixels(it) }
        assertEquals(emoteMaps.size, emoteMaps.map { it.contentHashCode() }.distinct().size)
        assertTrue(emoteMaps.all { arr -> arr.size == MOMO_EMOTE_PX * MOMO_EMOTE_PX && arr.any { it != 0 } })

        // All 6 Meowa studio OGG SFX assets exist with valid OggS header and audible gain
        assertEquals(6, MomoSfx.entries.size)
        val assetsRoot = sequenceOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }
        for (sfx in MomoSfx.entries) {
            val file = File(assetsRoot, sfx.assetPath)
            assertTrue("Missing Momo SFX asset: ${sfx.assetPath}", file.isFile && file.length() > 1024)
            assertTrue("Expected gentle headphone-audible gain for ${sfx.name}", sfx.gain in 0.22f..0.42f)
            val header = file.inputStream().use { s -> ByteArray(4).also { s.read(it) } }
            assertEquals("OggS", String(header, Charsets.US_ASCII))
        }
    }
}
