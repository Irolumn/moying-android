package com.moying.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceHolder
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

private object Media3RecoveryTuning {
    const val MaxAutomaticRetries = 2
    const val RetryDelayMillis = 1_100L
    const val StablePlaybackMillis = 12_000L
    const val NetworkRecoveryDelayMillis = 500L
    const val NetworkRecoveryCooldownMillis = 5_000L
    const val MinBufferMillis = 10_000
    const val MaxBufferMillis = 25_000
    const val BufferForPlaybackMillis = 1_000
    const val BufferForPlaybackAfterRebufferMillis = 2_000
}

/**
 * 次世代 Media3 (ExoPlayer) 播放内核：
 * - 显式构造 HlsMediaSource / ProgressiveMediaSource 工厂（零反射，R8 友好）
 * - 与进程级 StreamingCacheProxy 回环缓存代理无缝协同，共享本地离线缓存与下一集预取
 * - 原生接管音频焦点、耳机拔出暂停、精准 Seek 与硬解首帧渲染回调
 * - 支持主屏 SurfaceView 与悬浮小窗 TextureView Surface 零黑闪交接
 */
@OptIn(UnstableApi::class)
class Media3PlayerController(context: Context) : PlayerController {
    private val appContext = context.applicationContext
    private var exoPlayer: ExoPlayer? = null
    private var streamCache: StreamingCacheProxy? = null
    private var holder: SurfaceHolder? = null
    private var attachedSurface: Surface? = null
    private var outputSurface: Surface? = null
    private val hasOutputSurface: Boolean get() = holder?.surface?.isValid == true || outputSurface?.isValid == true

    private var source = ""
    private var sourceCacheKey = ""
    private var sourceHeaders = emptyMap<String, String>()
    private var desiredNextSource = ""
    private var desiredNextCacheKey = ""
    private var desiredNextHeaders = emptyMap<String, String>()
    private var resumePosition = Playback.Start
    private var durationHint = Playback.Start
    private var playRequested = false
    private var completed = false
    private var sourceGeneration = 0L
    private var automaticRetries = 0
    private var decoderRecoveryAttempted = false
    private var triedAlternateContainer = false
    private var usingHls = false
    private var waitingForNetworkRecovery = false
    private var stablePlaybackSince = 0L
    private var lastObservedPosition = 0L
    private var lastNetworkRecoveryAt = -Media3RecoveryTuning.NetworkRecoveryCooldownMillis

    private val handler = Handler(Looper.getMainLooper())
    private val pausedFrameNotifyQueued = AtomicBoolean(false)
    @Volatile
    private var livePlayingFlag = false
    private var retryTask: Runnable? = null
    private var networkRecoveryTask: Runnable? = null
    private var networkCallbackRegistered = false
    private val connectivity = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        private var usableNetwork: Network? = null
        override fun onAvailable(network: Network) { scheduleNetworkRecovery() }
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            val usable = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            if (usable && usableNetwork != network) { usableNetwork = network; scheduleNetworkRecovery() }
            else if (!usable && usableNetwork == network) usableNetwork = null
        }
        override fun onLost(network: Network) { if (usableNetwork == network) usableNetwork = null }
    }

    private var playbackSpeed by mutableFloatStateOf(Playback.DefaultSpeed)
    override val engine: PlaybackEngine = PlaybackEngine.MEDIA3
    override var engineBadge by mutableStateOf("Media3")
        private set
    override var mainSurfaceAttached by mutableStateOf(false)
        private set
    override var isPlaying by mutableStateOf(false)
        private set
    override var isCompleted by mutableStateOf(false)
        private set
    override var isBuffering by mutableStateOf(false)
        private set
    override var hasRenderedVideoFrame by mutableStateOf(false)
        private set
    override var frameCommitVersion by mutableLongStateOf(0L)
        private set
    override var errorMessage: String? by mutableStateOf(null)
        private set
    override var videoAspectRatio: Float? by mutableStateOf<Float?>(null)
        private set
    override var bufferedPosition by mutableLongStateOf(0L)
        private set
    override var bufferingBytesPerSecond by mutableLongStateOf(0L)
        private set
    override var multiStreamBuffering by mutableStateOf(false)
        private set
    override var nextPreloadReady by mutableStateOf(false)
        private set
    override var nextBufferedDuration by mutableLongStateOf(0L)
        private set
    override var nextBufferedBytes by mutableLongStateOf(0L)
        private set
    override var nextPreloadDuration by mutableLongStateOf(0L)
        private set
    override var nextPreloadMessage: String? by mutableStateOf(null)
        private set
    override var audioTracks: List<MediaTrackOption> by mutableStateOf(emptyList())
        private set
    override var embeddedSubtitleTracks: List<MediaTrackOption> by mutableStateOf(emptyList())
        private set
    override var activeEmbeddedCueText: String? by mutableStateOf(null)
        private set
    override val speed: Float get() = playbackSpeed
    override val playbackRequested: Boolean get() = playRequested

    private val dataSourceFactory: DefaultDataSource.Factory by lazy {
        val httpFactory = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        DefaultDataSource.Factory(appContext, httpFactory)
    }

    private val playerListener = object : Player.Listener {
        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                val ratio = (videoSize.width * videoSize.pixelWidthHeightRatio) / videoSize.height.toFloat()
                if (ratio.isFinite() && ratio > 0f) videoAspectRatio = ratio
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val active = exoPlayer ?: return
            when (playbackState) {
                Player.STATE_BUFFERING -> {
                    captureConfirmedProgress()
                    completed = false
                    isCompleted = false
                    isBuffering = playRequested && hasOutputSurface
                    isPlaying = false
                    livePlayingFlag = false
                    waitingForNetworkRecovery = playRequested
                    stablePlaybackSince = 0L
                    syncCacheState()
                    if (isBuffering) runCatching { streamCache?.setNext("") }
                }
                Player.STATE_READY -> {
                    updateDurationFrom(active)
                    updateBufferedFrom(active)
                    completed = false
                    isCompleted = false
                    isBuffering = false
                    isPlaying = active.isPlaying
                    livePlayingFlag = isPlaying
                    waitingForNetworkRecovery = false
                    frameCommitVersion++
                    syncCacheState()
                }
                Player.STATE_ENDED -> {
                    captureConfirmedProgress()
                    if (durationHint > Playback.Start) resumePosition = maxOf(resumePosition, durationHint)
                    completed = true
                    isCompleted = true
                    isBuffering = false
                    isPlaying = false
                    livePlayingFlag = false
                    playRequested = false
                    syncCacheState()
                }
                Player.STATE_IDLE -> {
                    isPlaying = false
                    livePlayingFlag = false
                    isBuffering = false
                }
            }
        }

        override fun onIsPlayingChanged(playing: Boolean) {
            isPlaying = playing
            livePlayingFlag = playing
            if (playing) {
                isBuffering = false
                completed = false
                isCompleted = false
                waitingForNetworkRecovery = false
            }
            syncCacheState()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (!playWhenReady && (
                    reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY ||
                    reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS
                )
            ) {
                playRequested = false
                isBuffering = false
            }
        }

        override fun onRenderedFirstFrame() {
            if (hasOutputSurface) {
                hasRenderedVideoFrame = true
                frameCommitVersion++
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            refreshTrackOptions(tracks)
        }

        override fun onCues(cueGroup: CueGroup) {
            val combined = cueGroup.cues
                .mapNotNull { it.text?.toString()?.trim()?.takeIf(String::isNotEmpty) }
                .joinToString("\n")
                .ifBlank { null }
            activeEmbeddedCueText = combined
        }

        override fun onPlayerError(error: PlaybackException) {
            handlePlayerError(error)
        }
    }

    private fun refreshTrackOptions(tracks: Tracks) {
        val audio = ArrayList<MediaTrackOption>()
        val subs = ArrayList<MediaTrackOption>()
        tracks.groups.forEachIndexed { groupIdx, group ->
            if (group.type != C.TRACK_TYPE_AUDIO && group.type != C.TRACK_TYPE_TEXT) return@forEachIndexed
            for (trackIdx in 0 until group.length) {
                if (!group.isTrackSupported(trackIdx)) continue
                val fmt = group.getTrackFormat(trackIdx)
                val selected = group.isTrackSelected(trackIdx)
                val option = MediaTrackOption(
                    id = "${group.type}:$groupIdx:$trackIdx",
                    label = formatTrackLabel(fmt, group.type, if (group.type == C.TRACK_TYPE_AUDIO) audio.size + 1 else subs.size + 1),
                    selected = selected,
                    groupIndex = groupIdx,
                    trackIndex = trackIdx,
                )
                if (group.type == C.TRACK_TYPE_AUDIO) audio += option else subs += option
            }
        }
        audioTracks = audio
        embeddedSubtitleTracks = subs
    }

    private fun formatTrackLabel(format: Format, trackType: Int, ordinal: Int): String {
        val rawLabel = format.label?.trim()?.takeIf { it.isNotEmpty() }
        val lang = format.language?.takeIf { it.isNotBlank() && !it.equals("und", ignoreCase = true) }?.let { code ->
            runCatching { java.util.Locale.forLanguageTag(code).getDisplayLanguage(java.util.Locale.SIMPLIFIED_CHINESE) }
                .getOrNull()?.takeIf { it.isNotBlank() } ?: code.uppercase(java.util.Locale.ROOT)
        }
        val base = when {
            rawLabel != null && lang != null && !rawLabel.contains(lang, ignoreCase = true) -> "$lang · $rawLabel"
            rawLabel != null -> rawLabel
            lang != null -> lang
            trackType == C.TRACK_TYPE_AUDIO -> "音轨 $ordinal"
            else -> "内嵌字幕 $ordinal"
        }
        if (trackType == C.TRACK_TYPE_AUDIO && format.channelCount > 0) {
            val ch = when (format.channelCount) {
                1 -> "单声道"
                2 -> "立体声"
                6 -> "5.1"
                8 -> "7.1"
                else -> "${format.channelCount}ch"
            }
            return "$base · $ch"
        }
        return base
    }

    override fun selectAudioTrack(option: MediaTrackOption) {
        val player = exoPlayer ?: return
        val group = player.currentTracks.groups.getOrNull(option.groupIndex) ?: return
        if (group.type != C.TRACK_TYPE_AUDIO || option.trackIndex !in 0 until group.length) return
        val params = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .addOverride(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
            .build()
        player.trackSelectionParameters = params
    }

    override fun selectEmbeddedSubtitleTrack(option: MediaTrackOption?) {
        val player = exoPlayer ?: return
        val builder = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
        if (option == null) {
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            activeEmbeddedCueText = null
        } else {
            val group = player.currentTracks.groups.getOrNull(option.groupIndex) ?: return
            if (group.type != C.TRACK_TYPE_TEXT || option.trackIndex !in 0 until group.length) return
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            builder.addOverride(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
        }
        player.trackSelectionParameters = builder.build()
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            val lower = decoderName.lowercase()
            val software = lower.startsWith("omx.google.") ||
                lower.startsWith("c2.android.") ||
                lower.startsWith("omx.ffmpeg") ||
                lower.contains(".sw.") ||
                lower.endsWith(".sw")
            engineBadge = if (software) "Media3 · 软解" else "Media3 · 硬解"
        }

        override fun onRenderedFirstFrame(
            eventTime: AnalyticsListener.EventTime,
            output: Any,
            renderTimeMs: Long,
        ) {
            val currentHolderSurface = holder?.surface
            val matchesOutput = (currentHolderSurface != null && output === currentHolderSurface) ||
                (outputSurface != null && output === outputSurface) ||
                hasOutputSurface
            if (matchesOutput) {
                hasRenderedVideoFrame = true
                frameCommitVersion++
            }
        }
    }

    private val videoFrameMetadataListener = VideoFrameMetadataListener { _, _, _, _ ->
        // 仅在非播放态（如暂停慢速 Seek 落地解码出新帧）合并通知主线程触发一次折射补采，正常播放零开销。
        if (!livePlayingFlag && pausedFrameNotifyQueued.compareAndSet(false, true)) {
            handler.post {
                pausedFrameNotifyQueued.set(false)
                if (exoPlayer != null) frameCommitVersion++
            }
        }
    }

    override fun attachSurface(holder: SurfaceHolder) {
        val surface = holder.surface
        if (surface == null || !surface.isValid) return
        val sameValidBinding = this.holder === holder && this.attachedSurface === surface && this.outputSurface == null
        this.outputSurface = null
        this.holder = holder
        this.attachedSurface = surface
        mainSurfaceAttached = true
        val current = exoPlayer
        if (current == null && source.isNotBlank() && errorMessage == null) {
            registerCurrentCache()
            openSource(forceContainer = null)
        } else if (current != null) {
            if (current.playerError != null && source.isNotBlank() && playRequested) {
                captureConfirmedProgress()
                releaseExoPlayer()
                openSource(forceContainer = usingHls)
                return
            }
            if (!sameValidBinding) {
                runCatching { current.setVideoSurfaceHolder(holder) }
            }
            if (playRequested) {
                current.playWhenReady = true
                if (current.playbackState == Player.STATE_IDLE) current.prepare()
            }
        }
    }

    override fun attachOutputSurface(surface: Surface) {
        if (!surface.isValid) return
        val sameValidBinding = this.holder == null && this.outputSurface === surface && this.attachedSurface === surface
        this.holder = null
        mainSurfaceAttached = false
        this.outputSurface = surface
        this.attachedSurface = surface
        val current = exoPlayer
        if (current == null && source.isNotBlank() && errorMessage == null) {
            registerCurrentCache()
            openSource(forceContainer = null)
        } else if (current != null) {
            if (!sameValidBinding) {
                runCatching { current.setVideoSurface(surface) }
            }
            if (playRequested) {
                current.playWhenReady = true
                if (current.playbackState == Player.STATE_IDLE) current.prepare()
            }
        }
    }

    override fun detachSurface(holder: SurfaceHolder?) {
        if (holder != null && this.holder !== holder) return
        val detachedHolder = this.holder
        captureConfirmedProgress()
        this.holder = null
        this.attachedSurface = null
        mainSurfaceAttached = false
        if (holder == null) this.outputSurface = null
        if (this.outputSurface == null) {
            exoPlayer?.let { current ->
                current.playWhenReady = false
                if (detachedHolder != null) runCatching { current.clearVideoSurfaceHolder(detachedHolder) }
                else runCatching { current.clearVideoSurface() }
            }
            isPlaying = false
            isBuffering = false
            hasRenderedVideoFrame = false
        }
    }

    override fun detachOutputSurface(surface: Surface?) {
        if (surface != null && this.outputSurface !== surface) return
        val detachedSurface = this.outputSurface
        captureConfirmedProgress()
        this.outputSurface = null
        this.attachedSurface = null
        if (surface == null) {
            this.holder = null
            mainSurfaceAttached = false
        }
        if (this.holder == null) {
            exoPlayer?.let { current ->
                current.playWhenReady = false
                if (detachedSurface != null) runCatching { current.clearVideoSurface(detachedSurface) }
                else runCatching { current.clearVideoSurface() }
            }
            isPlaying = false
            isBuffering = false
            hasRenderedVideoFrame = false
        }
    }

    override fun setDataSource(url: String, startMillis: Long) =
        setDataSource(url, startMillis, ContentCacheKey.fallback(url.trim()))

    override fun preload(url: String) = preload(url, ContentCacheKey.fallback(url.trim()))

    override fun setDataSource(url: String, startMillis: Long, contentKey: String) =
        setDataSource(url, startMillis, contentKey, emptyMap())

    override fun preload(url: String, contentKey: String) = preload(url, contentKey, emptyMap())

    override fun setDataSource(url: String, startMillis: Long, contentKey: String, headers: Map<String, String>) {
        captureConfirmedProgress()
        sourceGeneration++
        cancelRetry()
        cancelNetworkRecovery()
        waitingForNetworkRecovery = false
        stablePlaybackSince = 0L
        automaticRetries = 0
        decoderRecoveryAttempted = false
        triedAlternateContainer = false
        ensureNetworkCallback()
        val nextSource = url.trim()
        val requestHeaders = MediaRequestHeaders.normalize(headers)
        releasePreload()
        source = nextSource
        sourceCacheKey = contentKey
        sourceHeaders = requestHeaders
        resumePosition = startMillis.coerceAtLeast(Playback.Start)
        durationHint = Playback.Start
        errorMessage = null
        completed = false
        isCompleted = false
        hasRenderedVideoFrame = false
        videoAspectRatio = null
        bufferedPosition = Playback.Start
        audioTracks = emptyList()
        embeddedSubtitleTracks = emptyList()
        activeEmbeddedCueText = null
        engineBadge = "Media3"
        playRequested = source.isNotBlank()
        isBuffering = playRequested
        if (source.isBlank()) {
            releaseExoPlayer()
            streamCache?.releasePlayback()
            errorMessage = "片源地址为空"
            return
        }
        registerCurrentCache()
        if (hasOutputSurface) openSource(forceContainer = null)
        else releaseExoPlayer()
    }

    override fun preload(url: String, contentKey: String, headers: Map<String, String>) {
        val nextSource = url.trim()
        val requestHeaders = MediaRequestHeaders.normalize(headers)
        if (nextSource.isBlank() || (nextSource == source && requestHeaders == sourceHeaders)) {
            releasePreload()
            return
        }
        if (!PlaybackNetworkPreferences.readNextEpisode(appContext)) {
            releasePreload()
            nextPreloadMessage = "下一集预取已关闭"
            refreshCacheProgress()
            return
        }
        if (desiredNextSource != nextSource || desiredNextCacheKey != contentKey || desiredNextHeaders != requestHeaders) {
            desiredNextSource = nextSource
            desiredNextCacheKey = contentKey
            desiredNextHeaders = requestHeaders
        }
        syncCacheState()
        if (!playRequested || !isPlaying || isBuffering || !hasOutputSurface || streamCache?.canPreload() != true) {
            runCatching { streamCache?.setNext("") }
            nextPreloadMessage = "下一集等待当前集缓冲"
            refreshCacheProgress()
            return
        }
        runCatching { cache().setNext(nextSource, contentKey, requestHeaders) }
        nextPreloadMessage = "下一集预缓冲中"
        refreshCacheProgress()
    }

    override fun prepare(durationMillis: Long, startMillis: Long) {
        if (durationMillis > Playback.Start) durationHint = durationMillis
        resumePosition = startMillis.coerceAtLeast(Playback.Start)
        if (source.isNotBlank() && exoPlayer == null && hasOutputSurface && errorMessage == null) {
            registerCurrentCache()
            openSource(forceContainer = null)
        }
    }

    override fun play() {
        if (source.isBlank()) {
            errorMessage = "片源地址为空"
            return
        }
        playRequested = true
        if (completed) {
            completed = false
            isCompleted = false
            resumePosition = Playback.Start
        }
        val current = exoPlayer
        if (errorMessage != null || current == null) {
            errorMessage = null
            automaticRetries = 0
            decoderRecoveryAttempted = false
            triedAlternateContainer = false
            registerCurrentCache()
            if (hasOutputSurface) openSource(forceContainer = null)
            return
        }
        if (current.playbackState == Player.STATE_ENDED) {
            current.seekTo(Playback.Start)
        } else if (current.playbackState == Player.STATE_IDLE) {
            current.prepare()
        }
        if (hasOutputSurface) {
            applyOutputSurface(current)
            current.playWhenReady = true
        }
    }

    override fun pause() {
        captureConfirmedProgress()
        cancelRetry()
        playRequested = false
        isBuffering = false
        isPlaying = false
        exoPlayer?.playWhenReady = false
        syncCacheState()
    }

    override fun seek(positionMillis: Long) {
        val maxDuration = getDuration()
        val target = if (maxDuration > Playback.Start) {
            positionMillis.coerceIn(Playback.Start, maxDuration)
        } else positionMillis.coerceAtLeast(Playback.Start)
        resumePosition = target
        completed = false
        isCompleted = false
        val current = exoPlayer ?: return
        current.seekTo(target)
        streamCache?.positionMillis = target
    }

    override fun setSpeed(speed: Float) {
        if (speed !in Playback.AllowedSpeeds) return
        playbackSpeed = speed
        streamCache?.playbackSpeed = speed
        exoPlayer?.setPlaybackParameters(PlaybackParameters(speed))
    }

    override fun getPosition(): Long {
        val current = exoPlayer
        if (current != null && current.playbackState != Player.STATE_IDLE) {
            val pos = current.currentPosition
            if (pos >= Playback.Start) {
                resumePosition = pos
                updateDurationFrom(current)
                updateBufferedFrom(current)
                observeStablePlayback()
            }
        }
        syncCacheState()
        refreshCacheProgress()
        return resumePosition
    }

    override fun getDuration(): Long {
        exoPlayer?.let(::updateDurationFrom)
        return durationHint
    }

    override fun trimRetainedResources(releaseCurrent: Boolean) {
        releasePreload()
        if (!releaseCurrent) return
        captureConfirmedProgress()
        val wasCompleted = completed
        sourceGeneration++
        playRequested = false
        releaseExoPlayer()
        completed = wasCompleted
        isCompleted = wasCompleted
        streamCache?.releasePlayback()
        streamCache = null
    }

    override fun release() {
        captureConfirmedProgress()
        sourceGeneration++
        playRequested = false
        cancelRetry()
        cancelNetworkRecovery()
        if (networkCallbackRegistered) runCatching { connectivity.unregisterNetworkCallback(networkCallback) }
        networkCallbackRegistered = false
        waitingForNetworkRecovery = false
        automaticRetries = 0
        releaseExoPlayer()
        releasePreload()
        streamCache?.releasePlayback()
        streamCache = null
        source = ""
        sourceCacheKey = ""
        sourceHeaders = emptyMap()
        holder = null
        attachedSurface = null
        outputSurface = null
        mainSurfaceAttached = false
        resumePosition = Playback.Start
        durationHint = Playback.Start
        errorMessage = null
    }

    private fun openSource(forceContainer: Boolean?) {
        if (source.isBlank()) return
        cancelRetry()
        val generation = sourceGeneration
        val proxiedUrl = try {
            playableUrl(source, sourceCacheKey, sourceHeaders)
        } catch (_: IOException) {
            fail("无法准备片源连接，请重试或换源", recoverable = false)
            return
        }
        val useHls = forceContainer ?: (
            proxiedUrl.contains(".m3u", ignoreCase = true) ||
                source.contains(".m3u", ignoreCase = true) ||
                streamCache?.isKnownHls(source, sourceCacheKey, sourceHeaders) == true
            )
        usingHls = useHls
        val current = ensureExoPlayer()
        if (sourceGeneration != generation) return
        errorMessage = null
        isBuffering = playRequested
        hasRenderedVideoFrame = false
        engineBadge = "Media3"
        val itemBuilder = MediaItem.Builder().setUri(proxiedUrl)
        if (useHls) itemBuilder.setMimeType(MimeTypes.APPLICATION_M3U8)
        val mediaItem = itemBuilder.build()
        val mediaSource = if (useHls) {
            HlsMediaSource.Factory(dataSourceFactory)
                .setAllowChunklessPreparation(true)
                .createMediaSource(mediaItem)
        } else {
            ProgressiveMediaSource.Factory(dataSourceFactory)
                .createMediaSource(mediaItem)
        }
        applyOutputSurface(current)
        current.setPlaybackParameters(PlaybackParameters(playbackSpeed))
        current.setMediaSource(mediaSource, resumePosition.coerceAtLeast(Playback.Start))
        current.playWhenReady = playRequested && hasOutputSurface
        current.prepare()
    }

    private fun ensureExoPlayer(): ExoPlayer {
        exoPlayer?.let { return it }
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                Media3RecoveryTuning.MinBufferMillis,
                Media3RecoveryTuning.MaxBufferMillis,
                Media3RecoveryTuning.BufferForPlaybackMillis,
                Media3RecoveryTuning.BufferForPlaybackAfterRebufferMillis,
            )
            .build()
        val attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        return ExoPlayer.Builder(appContext)
            .setLoadControl(loadControl)
            .setAudioAttributes(attrs, /* handleAudioFocus= */ true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { created ->
                created.setSeekParameters(SeekParameters.EXACT)
                created.addListener(playerListener)
                created.addAnalyticsListener(analyticsListener)
                created.setVideoFrameMetadataListener(videoFrameMetadataListener)
                exoPlayer = created
            }
    }

    private fun applyOutputSurface(target: ExoPlayer) {
        val currentHolder = holder
        val currentSurface = outputSurface
        when {
            currentHolder != null && currentHolder.surface?.isValid == true -> runCatching { target.setVideoSurfaceHolder(currentHolder) }
            currentSurface != null && currentSurface.isValid -> runCatching { target.setVideoSurface(currentSurface) }
            else -> runCatching { target.clearVideoSurface() }
        }
    }

    private fun handlePlayerError(error: PlaybackException) {
        captureConfirmedProgress()
        // 无扩展名代理流误判封装格式时，自动切换一次 HLS / Progressive 容器探测重试。
        val isFormatMismatch = hasCause<UnrecognizedInputFormatException>(error) ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
        if (isFormatMismatch && !triedAlternateContainer && source.isNotBlank()) {
            triedAlternateContainer = true
            val flipped = !usingHls
            openSource(forceContainer = flipped)
            return
        }
        // 屏幕旋转或画布切换偶发硬件解码器 Surface 重绑异常时，按当前已确认进度静默重建一次解码器自愈。
        val isSurfaceOrDecoderGlitch = error.errorCode in 4001..4005 || error.errorCode == 7001
        if (isSurfaceOrDecoderGlitch && !decoderRecoveryAttempted && playRequested && hasOutputSurface && source.isNotBlank()) {
            decoderRecoveryAttempted = true
            isBuffering = true
            releaseExoPlayer()
            openSource(forceContainer = usingHls)
            return
        }
        val ioRecoverable = error.errorCode in 2000..2999
        val message = when {
            error.errorCode in 2000..2999 -> "片源网络连接中断，请重试或换源"
            error.errorCode in 4000..4999 -> "当前设备 Media3 解码异常，可切至系统内核续播"
            else -> "片源暂时无法播放（Media3/${error.errorCode}）"
        }
        fail(message, recoverable = ioRecoverable)
    }

    private inline fun <reified T : Throwable> hasCause(error: Throwable?): Boolean {
        var cursor = error
        var depth = 0
        while (cursor != null && depth++ < 8) {
            if (cursor is T) return true
            cursor = cursor.cause
        }
        return false
    }

    private fun fail(message: String, recoverable: Boolean) {
        isPlaying = false
        isBuffering = false
        if (recoverable && playRequested && hasOutputSurface && automaticRetries < Media3RecoveryTuning.MaxAutomaticRetries) {
            automaticRetries++
            waitingForNetworkRecovery = true
            isBuffering = true
            val generation = sourceGeneration
            val delayMillis = Media3RecoveryTuning.RetryDelayMillis * automaticRetries
            cancelRetry()
            retryTask = Runnable {
                if (sourceGeneration == generation && playRequested && hasOutputSurface) {
                    openSource(forceContainer = null)
                }
            }.also { handler.postDelayed(it, delayMillis) }
            return
        }
        errorMessage = message
        waitingForNetworkRecovery = recoverable && playRequested
        syncCacheState()
    }

    private fun observeStablePlayback() {
        val now = SystemClock.elapsedRealtime()
        if (!isPlaying || isBuffering || !playRequested || completed) {
            stablePlaybackSince = 0L
            lastObservedPosition = resumePosition
            return
        }
        if (resumePosition > lastObservedPosition) {
            lastObservedPosition = resumePosition
            if (stablePlaybackSince == 0L) stablePlaybackSince = now
            if (now - stablePlaybackSince >= Media3RecoveryTuning.StablePlaybackMillis) {
                automaticRetries = 0
                decoderRecoveryAttempted = false
                waitingForNetworkRecovery = false
            }
        }
    }

    private fun updateDurationFrom(active: ExoPlayer) {
        val dur = active.duration
        if (dur != C.TIME_UNSET && dur > Playback.Start) durationHint = dur
    }

    private fun updateBufferedFrom(active: ExoPlayer) {
        val buf = active.bufferedPosition
        if (buf != C.TIME_UNSET && buf >= Playback.Start) {
            bufferedPosition = if (durationHint > Playback.Start) buf.coerceIn(Playback.Start, durationHint) else buf
            streamCache?.nativeBufferedPosition = bufferedPosition
        }
    }

    private fun captureConfirmedProgress() {
        val current = exoPlayer ?: return
        if (current.playbackState != Player.STATE_IDLE) {
            val pos = current.currentPosition
            if (pos > Playback.Start) resumePosition = pos
        }
    }

    private fun syncCacheState() {
        val cache = streamCache ?: return
        cache.positionMillis = resumePosition
        cache.nativeBufferedPosition = bufferedPosition
        cache.playbackSpeed = playbackSpeed
        // 仅在用户主动播放且正在缓冲时标记前台占用，暂停或切离播放页时绝不拖慢后台离线并行下载。
        cache.foregroundBuffering = playRequested && isBuffering
        multiStreamBuffering = cache.multiStreamBufferActive()
        bufferingBytesPerSecond = if (playRequested && isBuffering) cache.playbackBytesPerSecond() else 0L
    }

    private fun ensureNetworkCallback() {
        if (networkCallbackRegistered) return
        networkCallbackRegistered = runCatching {
            connectivity.registerDefaultNetworkCallback(networkCallback)
            true
        }.getOrDefault(false)
    }

    private fun scheduleNetworkRecovery() {
        val now = SystemClock.elapsedRealtime()
        if (!waitingForNetworkRecovery || !playRequested || !hasOutputSurface) return
        if (now - lastNetworkRecoveryAt < Media3RecoveryTuning.NetworkRecoveryCooldownMillis) return
        lastNetworkRecoveryAt = now
        cancelNetworkRecovery()
        val generation = sourceGeneration
        networkRecoveryTask = Runnable {
            if (sourceGeneration == generation && waitingForNetworkRecovery && playRequested && hasOutputSurface) {
                automaticRetries = 0
                errorMessage = null
                openSource(forceContainer = null)
            }
        }.also { handler.postDelayed(it, Media3RecoveryTuning.NetworkRecoveryDelayMillis) }
    }

    private fun cancelRetry() {
        retryTask?.let(handler::removeCallbacks)
        retryTask = null
    }

    private fun cancelNetworkRecovery() {
        networkRecoveryTask?.let(handler::removeCallbacks)
        networkRecoveryTask = null
    }

    private fun releaseExoPlayer() {
        cancelRetry()
        val old = exoPlayer
        exoPlayer = null
        isPlaying = false
        livePlayingFlag = false
        isBuffering = false
        hasRenderedVideoFrame = false
        videoAspectRatio = null
        bufferedPosition = Playback.Start
        if (old != null) {
            runCatching { old.clearVideoFrameMetadataListener(videoFrameMetadataListener) }
            runCatching { old.removeListener(playerListener) }
            runCatching { old.removeAnalyticsListener(analyticsListener) }
            runCatching { old.clearVideoSurface() }
            runCatching { old.release() }
        }
    }

    private fun releasePreload() {
        desiredNextSource = ""
        desiredNextCacheKey = ""
        desiredNextHeaders = emptyMap()
        nextPreloadReady = false
        nextBufferedDuration = 0L
        nextBufferedBytes = 0L
        nextPreloadDuration = 0L
        nextPreloadMessage = null
        streamCache?.setNext("")
    }

    private fun cache(): StreamingCacheProxy =
        streamCache ?: StreamingCacheProxy.get(appContext).also { streamCache = it }

    private fun registerCurrentCache() {
        runCatching { cache().setCurrent(source, resumePosition, sourceCacheKey, sourceHeaders) }
    }

    private fun playableUrl(url: String, contentKey: String, headers: Map<String, String>): String {
        val proxied = runCatching { cache().proxyUrl(url, contentKey, headers) }.getOrDefault(url)
        if (headers.isNotEmpty() && proxied == url) throw IOException("无法准备回源请求")
        return proxied
    }

    private fun refreshCacheProgress() {
        val address = desiredNextSource.takeIf { it.isNotBlank() } ?: return
        val stats = streamCache?.stats(address, desiredNextCacheKey, desiredNextHeaders) ?: StreamCacheStats()
        nextBufferedBytes = stats.bytes
        nextPreloadDuration = stats.totalDurationMillis
        nextBufferedDuration = maxOf(stats.durationMillis, if (stats.complete) nextPreloadDuration else 0L)
        nextPreloadReady = nextBufferedDuration > 0L || stats.complete
    }
}
