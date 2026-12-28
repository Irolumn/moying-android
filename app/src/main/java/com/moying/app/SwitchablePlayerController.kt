package com.moying.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 稳定的播放内核门面：
 * 对外保持单一 PlayerController 引用，内部可在 Media3 (ExoPlayer) 与系统原生 MediaPlayer 间
 * 主线程原子热切换，无缝保留当前片源、确认进度、倍速、画布与下一集预取目标。
 */
class SwitchablePlayerController(context: Context) : PlayerController {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private var delegate by mutableStateOf<PlayerController>(
        createEngine(PlaybackNetworkPreferences.readPlaybackEngine(appContext)),
    )

    private var activeHolder: SurfaceHolder? = null
    private var activeOutputSurface: Surface? = null
    private var currentUrl = ""
    private var currentContentKey = ""
    private var currentHeaders = emptyMap<String, String>()
    private var currentDurationHint = Playback.Start
    private var nextUrl = ""
    private var nextContentKey = ""
    private var nextHeaders = emptyMap<String, String>()

    private fun createEngine(engine: PlaybackEngine): PlayerController = when (engine) {
        PlaybackEngine.MEDIA3 -> Media3PlayerController(appContext)
        PlaybackEngine.SYSTEM -> AndroidPlayerController(appContext)
    }

    override val engine: PlaybackEngine get() = delegate.engine
    override val engineBadge: String get() = delegate.engineBadge
    override val streamInfo: VideoStreamInfo? get() = delegate.streamInfo
    override val isPlaying: Boolean get() = delegate.isPlaying
    override val playbackRequested: Boolean get() = delegate.playbackRequested
    override val isCompleted: Boolean get() = delegate.isCompleted
    override val speed: Float get() = delegate.speed
    override val isMuted: Boolean get() = delegate.isMuted
    override val volumeBoost: Float get() = delegate.volumeBoost
    override val isBuffering: Boolean get() = delegate.isBuffering
    override val waitingForConnection: Boolean get() = delegate.waitingForConnection
    override val reconnectAttempt: Int get() = delegate.reconnectAttempt
    override val hasRenderedVideoFrame: Boolean get() = delegate.hasRenderedVideoFrame
    override val frameCommitVersion: Long get() = delegate.frameCommitVersion
    override val mainSurfaceAttached: Boolean get() = delegate.mainSurfaceAttached
    override val errorMessage: String? get() = delegate.errorMessage
    override val videoAspectRatio: Float? get() = delegate.videoAspectRatio
    override val bufferedPosition: Long get() = delegate.bufferedPosition
    override val bufferingBytesPerSecond: Long get() = delegate.bufferingBytesPerSecond
    override val multiStreamBuffering: Boolean get() = delegate.multiStreamBuffering
    override val nextPreloadReady: Boolean get() = delegate.nextPreloadReady
    override val nextBufferedDuration: Long get() = delegate.nextBufferedDuration
    override val nextBufferedBytes: Long get() = delegate.nextBufferedBytes
    override val nextPreloadDuration: Long get() = delegate.nextPreloadDuration
    override val nextPreloadMessage: String? get() = delegate.nextPreloadMessage
    override val audioTracks: List<MediaTrackOption> get() = delegate.audioTracks
    override val embeddedSubtitleTracks: List<MediaTrackOption> get() = delegate.embeddedSubtitleTracks
    override val activeEmbeddedCueText: String? get() = delegate.activeEmbeddedCueText

    override fun selectAudioTrack(option: MediaTrackOption) = delegate.selectAudioTrack(option)

    override fun selectEmbeddedSubtitleTrack(option: MediaTrackOption?) = delegate.selectEmbeddedSubtitleTrack(option)

    override fun switchEngine(target: PlaybackEngine, persist: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { switchEngine(target, persist) }
            return
        }
        if (persist) PlaybackNetworkPreferences.writePlaybackEngine(appContext, target)
        if (delegate.engine == target && delegate.errorMessage == null) return

        val old = delegate
        val snapPosition = old.getPosition().coerceAtLeast(Playback.Start)
        val snapDuration = maxOf(old.getDuration(), currentDurationHint)
        val snapSpeed = old.speed
        val snapMuted = old.isMuted
        val snapBoost = old.volumeBoost
        val shouldPlay = old.playbackRequested || old.errorMessage != null
        val savedHolder = activeHolder
        val savedSurface = activeOutputSurface?.takeIf { it.isValid }
        val savedUrl = currentUrl
        val savedKey = currentContentKey
        val savedHeaders = currentHeaders

        old.release()
        val replacement = createEngine(target)
        delegate = replacement
        replacement.setSpeed(snapSpeed)
        replacement.setMuted(snapMuted)
        replacement.setVolumeBoost(snapBoost)

        when {
            savedHolder != null -> replacement.attachSurface(savedHolder)
            savedSurface != null -> replacement.attachOutputSurface(savedSurface)
        }
        if (savedUrl.isNotBlank()) {
            replacement.setDataSource(savedUrl, snapPosition, savedKey, savedHeaders)
            replacement.prepare(snapDuration, snapPosition)
            if (shouldPlay) replacement.play() else replacement.pause()
        }
    }

    override fun attachSurface(holder: SurfaceHolder) {
        activeOutputSurface = null
        activeHolder = holder
        delegate.attachSurface(holder)
    }

    override fun detachSurface(holder: SurfaceHolder?) {
        if (holder == null || activeHolder === holder) activeHolder = null
        if (holder == null) activeOutputSurface = null
        delegate.detachSurface(holder)
    }

    override fun attachOutputSurface(surface: Surface) {
        if (!surface.isValid) return
        activeHolder = null
        activeOutputSurface = surface
        delegate.attachOutputSurface(surface)
    }

    override fun detachOutputSurface(surface: Surface?) {
        if (surface == null || activeOutputSurface === surface) activeOutputSurface = null
        if (surface == null) activeHolder = null
        delegate.detachOutputSurface(surface)
    }

    override fun trimRetainedResources(releaseCurrent: Boolean) {
        if (releaseCurrent) {
            nextUrl = ""
            nextContentKey = ""
            nextHeaders = emptyMap()
        }
        delegate.trimRetainedResources(releaseCurrent)
    }

    override fun release() {
        activeHolder = null
        activeOutputSurface = null
        currentUrl = ""
        currentContentKey = ""
        currentHeaders = emptyMap()
        currentDurationHint = Playback.Start
        nextUrl = ""
        nextContentKey = ""
        nextHeaders = emptyMap()
        delegate.release()
    }

    override fun setDataSource(url: String, startMillis: Long) =
        setDataSource(url, startMillis, ContentCacheKey.fallback(url.trim()), emptyMap())

    override fun setDataSource(url: String, startMillis: Long, contentKey: String) =
        setDataSource(url, startMillis, contentKey, emptyMap())

    override fun setDataSource(url: String, startMillis: Long, contentKey: String, headers: Map<String, String>) {
        currentUrl = url.trim()
        currentContentKey = contentKey
        currentHeaders = headers
        currentDurationHint = Playback.Start
        delegate.setDataSource(url, startMillis, contentKey, headers)
    }

    override fun preload(url: String) = preload(url, ContentCacheKey.fallback(url.trim()), emptyMap())

    override fun preload(url: String, contentKey: String) = preload(url, contentKey, emptyMap())

    override fun preload(url: String, contentKey: String, headers: Map<String, String>) {
        nextUrl = url.trim()
        nextContentKey = contentKey
        nextHeaders = headers
        delegate.preload(url, contentKey, headers)
    }

    override fun prepare(durationMillis: Long, startMillis: Long) {
        if (durationMillis > Playback.Start) currentDurationHint = durationMillis
        delegate.prepare(durationMillis, startMillis)
    }

    override fun play() = delegate.play()

    override fun pause() = delegate.pause()

    override fun seek(positionMillis: Long) = delegate.seek(positionMillis)

    override fun setSpeed(speed: Float) = delegate.setSpeed(speed)

    override fun setMuted(muted: Boolean) = delegate.setMuted(muted)

    override fun setVolumeBoost(boost: Float) = delegate.setVolumeBoost(boost)

    override fun getPosition(): Long = delegate.getPosition()

    override fun getDuration(): Long = delegate.getDuration()
}
