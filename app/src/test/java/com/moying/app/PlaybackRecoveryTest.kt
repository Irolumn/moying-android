package com.moying.app

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import org.junit.Assert.*
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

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

    @Test fun softwareDecoderDetectionDistinguishesHardwareAndSoftwareCodecs() {
        assertTrue(isSoftwareDecoderName("c2.android.hevc.decoder"))
        assertTrue(isSoftwareDecoderName("OMX.google.h264.decoder"))
        assertTrue(isSoftwareDecoderName("OMX.ffmpeg.avc.decoder"))
        assertTrue(isSoftwareDecoderName("c2.vendor.av1.sw.decoder"))
        assertTrue(isSoftwareDecoderName("c2.vendor.hevc.sw"))
        assertFalse(isSoftwareDecoderName("c2.qti.hevc.decoder"))
        assertFalse(isSoftwareDecoderName("c2.mtk.hevc.decoder"))
        assertFalse(isSoftwareDecoderName("OMX.Exynos.hevc.dec"))
    }

    @Test fun hardwareDecoderBlacklistOnlyTargetsGenuineCodecFailures() {
        assertTrue(shouldBlacklistHardwareDecoderOnError(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertTrue(shouldBlacklistHardwareDecoderOnError(PlaybackException.ERROR_CODE_DECODING_FAILED))
        assertTrue(shouldBlacklistHardwareDecoderOnError(PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES))
        assertFalse(shouldBlacklistHardwareDecoderOnError(PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED))
        assertFalse(shouldBlacklistHardwareDecoderOnError(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED))
        assertFalse(shouldBlacklistHardwareDecoderOnError(PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED))
        assertFalse(shouldBlacklistHardwareDecoderOnError(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
    }

    @Test fun recoveryDecoderFilterSkipsCrashedHardwareWithoutEmptyingList() {
        val codecs = listOf("c2.qti.hevc.decoder", "c2.android.hevc.decoder")
        assertEquals(
            codecs,
            filterRecoveryDecoders(codecs, emptySet()) { it },
        )
        assertEquals(
            listOf("c2.android.hevc.decoder"),
            filterRecoveryDecoders(codecs, setOf("c2.qti.hevc.decoder")) { it },
        )
        assertEquals(
            codecs,
            filterRecoveryDecoders(codecs, codecs.toSet()) { it },
        )
    }

    @Test fun media3LoadRetryAbortsPermanentErrorsAndAllowsTransientNetworkFailures() {
        assertTrue(shouldAbortMedia3LoadRetry(SSLHandshakeException("cert")))
        assertTrue(shouldAbortMedia3LoadRetry(SSLPeerUnverifiedException("unverified")))
        assertTrue(shouldAbortMedia3LoadRetry(FileNotFoundException("missing")))
        assertTrue(shouldAbortMedia3LoadRetry(IOException(FileNotFoundException("wrapped"))))
        assertFalse(shouldAbortMedia3LoadRetry(IOException("reset by peer")))
        assertFalse(shouldAbortMedia3LoadRetry(SocketTimeoutException("read timed out")))
        assertFalse(shouldAbortMedia3LoadRetry(null))
    }

    @Test fun media3ControllerWiresDecoderFallbackAndHlsLoadErrorPolicy() {
        val controllerFile = listOf(
            java.io.File("src/main/java/com/moying/app/Media3PlayerController.kt"),
            java.io.File("app/src/main/java/com/moying/app/Media3PlayerController.kt"),
        ).firstOrNull { it.isFile } ?: return
        val source = controllerFile.readText()
        assertTrue(
            "Media3PlayerController should enable DefaultRenderersFactory decoder fallback",
            source.contains(".setEnableDecoderFallback(true)"),
        )
        assertTrue(
            "HlsMediaSource.Factory should share bounded LoadErrorHandlingPolicy",
            Regex("""HlsMediaSource\.Factory\(dataSourceFactory\)[\s\S]{0,200}\.setLoadErrorHandlingPolicy\(""").containsMatchIn(source),
        )
    }

    @Test fun videoStreamInfoRecognizesCinemascope4kHdrAndAudioSpecs() {
        assertEquals("4K", resolutionTagFor(3840, 1600))
        assertEquals("1080P", resolutionTagFor(1920, 800))
        assertEquals("2K", resolutionTagFor(2560, 1080))
        assertEquals("720P", resolutionTagFor(1280, 536))
        assertNull(resolutionTagFor(640, 360))
        assertEquals("60fps", highFrameRateTagFor(59.94f))
        assertEquals("120fps", highFrameRateTagFor(120f))
        assertNull(highFrameRateTagFor(23.976f))
        assertEquals("24fps", formatFrameRateChip(23.976f))
        assertEquals("47.5fps", formatFrameRateChip(47.5f))

        val video = mergeVideoFormatIntoStreamInfo(
            current = null,
            width = 3840,
            height = 1600,
            frameRate = 59.94f,
            mimeType = MimeTypes.VIDEO_H265,
            codecs = "hvc1.2.4.L150",
            colorTransfer = C.COLOR_TRANSFER_ST2084,
        )
        val full = mergeAudioFormatIntoStreamInfo(
            current = video,
            mimeType = MimeTypes.AUDIO_E_AC3,
            codecs = "ec-3",
            channelCount = 6,
        ).copy(
            decoderName = "c2.android.hevc.decoder",
            softwareDecoding = true,
            autoRecoveredToSoftware = true,
        )
        assertTrue(full.isPremiumSignal)
        assertEquals("4K HDR10", full.compactSpecBadge)
        assertTrue(full.detailChips.contains("4K (3840×1600)"))
        assertTrue(full.detailChips.contains("HDR10"))
        assertTrue(full.detailChips.contains("HEVC"))
        assertTrue(full.detailChips.contains("60fps"))
        assertTrue(full.detailChips.contains("E-AC-3 5.1"))
        assertTrue(full.detailChips.contains("软解 · 自动自愈"))
        assertEquals("Media3 · 软解自愈", formatMedia3EngineBadge(software = true, autoRecoveredToSoftware = true))
        assertEquals("Media3 · 硬解", formatMedia3EngineBadge(software = false, autoRecoveredToSoftware = false))
    }

    @Test fun engineCapsuleCompactsPrefixInFullscreenWhenSpecPresent() {
        val hdr4k = VideoStreamInfo(width = 3840, height = 2160, hdrLabel = "HDR10")
        assertEquals(
            "4K HDR10" to "Media3 · 硬解",
            formatEngineCapsuleText("Media3 · 硬解", hdr4k, multiStreamBuffering = false, compact = false),
        )
        assertEquals(
            "4K HDR10" to "硬解 · 多路",
            formatEngineCapsuleText("Media3 · 硬解", hdr4k, multiStreamBuffering = true, compact = true),
        )
        assertEquals(
            null to "Media3 · 硬解",
            formatEngineCapsuleText("Media3 · 硬解", null, multiStreamBuffering = false, compact = true),
        )
    }

    @Test fun volumeBoostMillibelsClampSafelyAndSuppressWhenMuted() {
        assertEquals(1.0f, clampVolumeBoost(Float.NaN), 0.001f)
        assertEquals(1.0f, clampVolumeBoost(0.2f), 0.001f)
        assertEquals(2.0f, clampVolumeBoost(3.5f), 0.001f)
        assertEquals(0, volumeBoostToMillibels(1.0f))
        assertEquals(0, volumeBoostToMillibels(1.005f))
        assertEquals(750, volumeBoostToMillibels(1.5f))
        assertEquals(1500, volumeBoostToMillibels(2.0f))
        assertEquals(0, volumeBoostToMillibels(2.0f, muted = true))
        assertEquals("135%", formatVolumeBoostPercent(1.35f))
    }

    @Test fun volumeGestureGlidesAcross100PercentIntoBoostAndBackCleanly() {
        val mid = resolveVolumeAndBoost(0.5f, maxVolume = 16, allowBoost = true)
        assertEquals(8, mid.systemVolume)
        assertEquals(1.0f, mid.volumeBoost, 0.001f)
        assertFalse(mid.boosted)
        assertEquals(0, mid.edge)

        val floor = resolveVolumeAndBoost(-0.2f, maxVolume = 16, allowBoost = true)
        assertEquals(0, floor.systemVolume)
        assertFalse(floor.boosted)
        assertEquals(-1, floor.edge)

        val boosted = resolveVolumeAndBoost(1.45f, maxVolume = 16, allowBoost = true)
        assertEquals(16, boosted.systemVolume)
        assertEquals(1.45f, boosted.volumeBoost, 0.001f)
        assertTrue(boosted.boosted)
        assertEquals(0, boosted.edge)

        val ceiling = resolveVolumeAndBoost(2.3f, maxVolume = 16, allowBoost = true)
        assertEquals(16, ceiling.systemVolume)
        assertEquals(2.0f, ceiling.volumeBoost, 0.001f)
        assertTrue(ceiling.boosted)
        assertEquals(1, ceiling.edge)

        val noBoostCeiling = resolveVolumeAndBoost(1.5f, maxVolume = 16, allowBoost = false)
        assertEquals(16, noBoostCeiling.systemVolume)
        assertEquals(1.0f, noBoostCeiling.volumeBoost, 0.001f)
        assertFalse(noBoostCeiling.boosted)
        assertEquals(1, noBoostCeiling.edge)
    }

    @Test fun volumeBoostResetsAcrossDifferentMoviesButPreservesSameSeriesEpisodes() {
        assertFalse(shouldResetVolumeBoostForMovieChange(null, "movie-a"))
        assertFalse(shouldResetVolumeBoostForMovieChange("movie-a", "movie-a"))
        assertTrue(shouldResetVolumeBoostForMovieChange("movie-a", "movie-b"))
    }

    @Test fun volumeGestureBoostResetsToDefaultAfterCrossing100PercentAndDroppingBackInSameGesture() {
        var appliedBoost = 1.0f
        val tracker = VolumeGestureBoostTracker(
            initialSystemVolume = 5,
            maxVolume = 15,
            initialBoost = appliedBoost,
        )
        assertFalse(tracker.boostOwnedByGesture)
        assertEquals(5f / 15f, tracker.startLevel, 0.001f)

        // 1. 仍在系统满格以下：不接管增强
        val climb = tracker.step(10f / 15f)
        assertEquals(10, climb.resolved.systemVolume)
        assertFalse(climb.resolved.boosted)
        assertFalse(climb.applyVolumeBoost)
        if (climb.applyVolumeBoost) appliedBoost = climb.resolved.volumeBoost
        assertEquals(1.0f, appliedBoost, 0.001f)

        // 2. 同一手势连续上滑越过 100%（例如 119%）：接管增强并写入 1.19f
        val boosted = tracker.step(1.19f)
        assertEquals(15, boosted.resolved.systemVolume)
        assertTrue(boosted.resolved.boosted)
        assertTrue(boosted.applyVolumeBoost)
        assertTrue(boosted.boostOwnedByGesture)
        if (boosted.applyVolumeBoost) appliedBoost = boosted.resolved.volumeBoost
        assertEquals(1.19f, appliedBoost, 0.001f)

        // 3. 不抬手直接回落至 8/15（53%）：必须把默认增益 1.0f 写回控制器，不残留 119%
        val dropped = tracker.step(8f / 15f)
        assertEquals(8, dropped.resolved.systemVolume)
        assertFalse(dropped.resolved.boosted)
        assertTrue(dropped.applyVolumeBoost)
        assertEquals(1.0f, dropped.resolved.volumeBoost, 0.001f)
        if (dropped.applyVolumeBoost) appliedBoost = dropped.resolved.volumeBoost
        assertEquals(1.0f, appliedBoost, 0.001f)

        // 4. 起手系统满格且已有 135% 增强，向下回落同样归零至 1.0f
        var fromMaxBoost = 1.35f
        val fromMaxTracker = VolumeGestureBoostTracker(
            initialSystemVolume = 15,
            maxVolume = 15,
            initialBoost = fromMaxBoost,
        )
        assertTrue(fromMaxTracker.boostOwnedByGesture)
        assertTrue(fromMaxTracker.initiallyBoosted)
        assertEquals(1.35f, fromMaxTracker.startLevel, 0.001f)
        val lowered = fromMaxTracker.step(8f / 15f)
        assertTrue(lowered.applyVolumeBoost)
        if (lowered.applyVolumeBoost) fromMaxBoost = lowered.resolved.volumeBoost
        assertEquals(1.0f, fromMaxBoost, 0.001f)
    }

    @Test fun volumeGestureStayingBelowMaxPreservesManualCinemaPreset() {
        var appliedBoost = 1.35f
        val tracker = VolumeGestureBoostTracker(
            initialSystemVolume = 5,
            maxVolume = 15,
            initialBoost = appliedBoost,
        )
        assertFalse(tracker.boostOwnedByGesture)
        assertFalse(tracker.initiallyBoosted)
        assertEquals(5f / 15f, tracker.startLevel, 0.001f)

        // 全程在系统音量 0%–100% 内调节（未进入增强区），绝不冲掉手动预设的 135%
        for (level in listOf(8f / 15f, 1.0f, 6f / 15f, 0f)) {
            val step = tracker.step(level)
            assertFalse(step.resolved.boosted)
            assertFalse(step.applyVolumeBoost)
            assertFalse(step.boostOwnedByGesture)
            if (step.applyVolumeBoost) appliedBoost = step.resolved.volumeBoost
        }
        assertEquals(1.35f, appliedBoost, 0.001f)
    }
}
