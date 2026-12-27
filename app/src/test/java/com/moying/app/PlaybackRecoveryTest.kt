package com.moying.app

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import org.junit.Assert.*
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException
import javax.net.ssl.SSLHandshakeException

class PlaybackRecoveryTest {
    @Test fun registrationIsNotAReconnect() {
        val net = DefaultNetworkChanges("wifi")
        net.available("wifi")
        assertFalse(net.capabilities("wifi", true))
        assertFalse(net.capabilities("wifi", true))
        assertFalse(net.offline)
    }

    @Test fun handoverAndOldCallbacksCannotDuplicateRecovery() {
        val net = DefaultNetworkChanges("wifi")
        net.capabilities("wifi", true)
        net.available("cell")
        net.lost("wifi")
        assertFalse(net.offline)
        assertFalse(net.capabilities("wifi", true))
        assertFalse(net.capabilities("cell", false))
        assertTrue(net.capabilities("cell", true))
        assertFalse(net.capabilities("cell", true))
        net.capabilities("cell", false)
        assertTrue(net.capabilities("cell", true))
    }

    @Test fun offlineStartAndReconnectHaveOneSignalEach() {
        val net = DefaultNetworkChanges<String>(null)
        assertTrue(net.offline)
        net.available("wifi")
        assertTrue(net.capabilities("wifi", valid = false, internet = true))
        assertFalse(net.capabilities("wifi", true))
        net.lost("wifi")
        assertTrue(net.offline)
        net.available("wifi")
        assertTrue(net.capabilities("wifi", true))
        assertFalse(net.capabilities("wifi", true))
    }

    @Test fun temporaryNetworkAndPermanentMediaErrorsAreDifferent() {
        assertTrue(retryablePlaybackError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, null))
        assertTrue(retryablePlaybackError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, null))
        assertFalse(retryablePlaybackError(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, IOException(FileNotFoundException())))
        assertFalse(retryablePlaybackError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, SSLHandshakeException("test")))
        assertFalse(retryablePlaybackError(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, null))
        assertFalse(retryablePlaybackError(PlaybackException.ERROR_CODE_DECODING_FAILED, null))
    }

    @Test fun httpRetriesAreLimitedToTemporaryErrors() {
        for (status in listOf(408, 425, 429, 500, 502, 503, 504)) assertTrue(retryablePlaybackStatus(status))
        for (status in listOf(200, 302, 400, 401, 403, 404, 410, 416)) assertFalse(retryablePlaybackStatus(status))
    }

    @Test fun noReconnectForLocalFilesOrLoopback() {
        assertFalse(isNetworkStream("file:///sdcard/video.mp4"))
        assertFalse(isNetworkStream("http://127.0.0.1:8055/offline"))
        assertFalse(isNetworkStream("http://[::1]:8055/offline"))
        assertTrue(isNetworkStream("https://example.invalid/video/index.m3u8"))
        assertTrue(isNetworkStream("http://[2001:db8::1]/video.mp4"))
    }

    @Test fun slowButGrowingBufferDoesNotTriggerWatchdog() {
        val clock = PlaybackStallClock()
        assertFalse(clock.stalled(0, 3000, 4000, true))
        assertFalse(clock.stalled(19000, 3000, 4400, true))
        assertFalse(clock.stalled(38000, 3000, 4400, true))
        assertTrue(clock.stalled(39000, 3000, 4400, true))
        clock.reset()
        assertFalse(clock.stalled(90000, 3000, 4400, true))
    }

    @Test fun stalledPlayingClockIgnoresBackgroundReadsAndResetsAfterSeek() {
        val clock = PlaybackStallClock()
        assertFalse(clock.stalled(0, 3000, 4000, false))
        assertTrue(clock.stalled(20000, 3000, 8000, false))
        assertFalse(clock.stalled(22000, 1000, 8000, false))
        assertFalse(clock.stalled(39000, 1010, 8000, false))
        assertFalse(clock.stalled(40000, 1010, 8000, true))
    }

    @Test fun media3ResetsNonIdleStateBeforeOpeningNextEpisode() {
        assertFalse(shouldResetMedia3BeforeOpen(Player.STATE_IDLE))
        assertTrue(shouldResetMedia3BeforeOpen(Player.STATE_ENDED))
        assertTrue(shouldResetMedia3BeforeOpen(Player.STATE_READY))
        assertTrue(shouldResetMedia3BeforeOpen(Player.STATE_BUFFERING))
    }

    @Test fun media3EnforcesPlayOnReadyOnlyWhenUnpausedAndUnsuppressed() {
        assertTrue(
            shouldEnforceMedia3PlayOnReady(
                playRequested = true,
                hasOutputSurface = true,
                playWhenReady = false,
                suppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE,
            ),
        )
        assertFalse(
            shouldEnforceMedia3PlayOnReady(
                playRequested = false,
                hasOutputSurface = true,
                playWhenReady = false,
                suppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE,
            ),
        )
        assertFalse(
            shouldEnforceMedia3PlayOnReady(
                playRequested = true,
                hasOutputSurface = false,
                playWhenReady = false,
                suppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE,
            ),
        )
        assertFalse(
            shouldEnforceMedia3PlayOnReady(
                playRequested = true,
                hasOutputSurface = true,
                playWhenReady = true,
                suppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_NONE,
            ),
        )
        assertFalse(
            shouldEnforceMedia3PlayOnReady(
                playRequested = true,
                hasOutputSurface = true,
                playWhenReady = false,
                suppressionReason = Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS,
            ),
        )
    }

    @Test fun centerPausePlayStaysHiddenDuringAutoNextEpisodeTransition() {
        val nextKey = ContentCacheKey.root("m1", "r1", 2)
        val prevKey = ContentCacheKey.root("m1", "r1", 1)
        assertFalse(
            shouldShowCenterPausePlay(
                active = true,
                locked = false,
                playbackKey = nextKey,
                loadedPlaybackKey = null,
                sessionSelectionKey = prevKey,
                playbackRequested = false,
                isBuffering = false,
                resolving = false,
                hasError = false,
                hasUrl = true,
                hasOpenPanel = false,
                showSpeed = false,
                hasFeedback = false,
                hasAutoNextCountdown = false,
            ),
        )
        assertTrue(
            shouldShowCenterPausePlay(
                active = true,
                locked = false,
                playbackKey = nextKey,
                loadedPlaybackKey = nextKey,
                sessionSelectionKey = nextKey,
                playbackRequested = false,
                isBuffering = false,
                resolving = false,
                hasError = false,
                hasUrl = true,
                hasOpenPanel = false,
                showSpeed = false,
                hasFeedback = false,
                hasAutoNextCountdown = false,
            ),
        )
    }

    @Test fun playerScreenAvoidsMidFunctionKeyAssignmentsThatDesyncComposeSlots() {
        val playerScreenFile = listOf(
            java.io.File("src/main/java/com/moying/app/PlayerScreen.kt"),
            java.io.File("app/src/main/java/com/moying/app/PlayerScreen.kt"),
        ).firstOrNull { it.isFile } ?: return
        val source = playerScreenFile.readText()
        assertFalse(
            "PlayerScreen must not assign val/var from top-level key(...) blocks before remember/DisposableEffect slots",
            Regex("""=\s*key\s*\(""").containsMatchIn(source),
        )
    }
}
