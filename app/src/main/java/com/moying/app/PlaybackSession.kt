package com.moying.app

import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

private object PlaybackRetention {
    /** 离开页面/暂停后几乎立即停下下一集预取，避免后台继续消耗流量。 */
    const val PreloadIdleMillis = 1_000L
    /** 内存紧张后仍保留一段冷却，避免轮询立刻重建刚回收的实例。 */
    const val MemoryTrimBlockMillis = 30_000L
    const val PlayerIdleMillis = 180_000L
}

/** 按影片而非单集保存，沿用已有备份设置。默认值不占记录，不落盘播放地址。 */
internal class MoviePlaybackSettings(context: Context, movieId: String) {
    private val prefs = context.applicationContext.getSharedPreferences("moying-playback", Context.MODE_PRIVATE)
    private val prefix = "movie-" + SourceImport.hash(movieId)

    var speed: Float
        get() = prefs.getFloat("$prefix-speed", Playback.DefaultSpeed)
            .takeIf { it in Playback.Speeds } ?: Playback.DefaultSpeed
        set(value) {
            if (value !in Playback.Speeds) return
            val edit = prefs.edit()
            if (value == Playback.DefaultSpeed) edit.remove("$prefix-speed") else edit.putFloat("$prefix-speed", value)
            edit.apply()
        }

    var scale: VideoScaleMode
        get() {
            val saved = prefs.getString("$prefix-scale", null)
            return VideoScaleMode.entries.firstOrNull { it.name == saved } ?: VideoScaleMode.FIT
        }
        set(value) {
            val edit = prefs.edit()
            if (value == VideoScaleMode.FIT) edit.remove("$prefix-scale") else edit.putString("$prefix-scale", value.name)
            edit.apply()
        }
}

/** 只保留最后一部影片；不持有 Activity、View、仓库或 Compose 回调。 */
data class RetainedPlayback(
    val movieId: String,
    val routeId: String,
    val episode: Int,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val originalEpisode: Episode? = null,
    val replay: Boolean = false,
    val requestId: Int = 0,
) {
    /** 内容身份键：原始地址不参与计算，缓存与播放去重共用。 */
    val key: String get() = ContentCacheKey.root(movieId, routeId, episode)

    // Cache identity stays shared, but callbacks must also belong to this particular viewing request.
    internal fun matches(expectedKey: String, expectedRequest: Int, expectedReplay: Boolean): Boolean =
        requestId == expectedRequest && replay == expectedReplay && key == expectedKey
}

/** 输入：应用上下文；输出：跨页面与 Activity 重建复用的单一播放会话。 */
class PlaybackSession private constructor(context: Context) {
    internal val failover = AutoSourceFailoverTracker()
    private val appContext = context.applicationContext
    val controller: PlayerController = SwitchablePlayerController(context.applicationContext)
    var selection by mutableStateOf<RetainedPlayback?>(null)
        private set
    private val handler = Handler(Looper.getMainLooper())
    private var hostOwner: Any? = null
    private var foregroundOwner by mutableStateOf<Any?>(null)
    private var visibleOwner: Any? = null
    private var visibleMovieId: String? = null
    private var miniPlayerOwner: Any? = null
    private var active = false
    private var resumeRequested = false
    private var suppressedHistoryKey: String? = null
    internal val tickets by lazy { ScreeningTickets(appContext) }
    private var ticketCheckedKey: String? = null

    internal fun onScreeningEnd(movie: Movie, route: PlaybackRoute): ScreeningTicket? {
        val current = selection ?: return null
        if (current.replay || !controller.isCompleted || current.key == suppressedHistoryKey || current.key == ticketCheckedKey ||
            current.movieId != movie.id || current.routeId != route.id) return null
        val ep = route.item(current.episode) ?: return null
        ticketCheckedKey = current.key
        return tickets.issue(movie, ep, route)
    }

    internal fun onBackgroundEnd(repository: MovieRepository) {
        val current = selection ?: return
        if (!controller.isCompleted || ticketCheckedKey == current.key) return
        val item = repository.getMovie(current.movieId) ?: OfflineCacheManager.get(appContext).movieFor(current.movieId) ?: return
        val line = repository.getPlaybackRoutes(item.id).firstOrNull { it.id == current.routeId }
            ?: OfflineCacheManager.get(appContext).routesFor(item.id).firstOrNull { it.id == current.routeId }
            ?: return
        onScreeningEnd(item, line)
    }
    private var preloadBlockedUntil = 0L
    private val releaseNext = Runnable {
        if (!active && !controller.playbackRequested) controller.trimRetainedResources(false)
    }
    private val releaseCurrent = Runnable {
        if (!active && !controller.playbackRequested) controller.trimRetainedResources(true)
    }

    /** 输入：宿主身份和前后台状态；输出：离开时暂停，短返仅恢复先前的播放意愿。 */
    fun setForeground(owner: Any, foreground: Boolean) {
        if (foreground) { hostOwner = owner; foregroundOwner = owner }
        else if (hostOwner === owner) foregroundOwner = null
        else return
        updateActivity()
    }

    internal fun isForeground(owner: Any) = foregroundOwner === owner

    /** 输入：播放页身份、影片及可见性；输出：页面销毁不释放已准备的媒体实例。 */
    fun setVisible(owner: Any, movieId: String, visible: Boolean) {
        if (visible) {
            visibleOwner = owner
            visibleMovieId = movieId
            if (miniPlayerOwner === owner) miniPlayerOwner = null
        } else if (visibleOwner === owner && visibleMovieId == movieId) {
            visibleOwner = null
            visibleMovieId = null
        } else return
        updateActivity()
    }

    /** 迷你播控胶囊在首页/片库页内联续播或暂停（退到后台时随 foregroundOwner 置空自动暂停）。 */
    fun setMiniPlayerActive(owner: Any, playing: Boolean) {
        if (playing) {
            if (selection?.url.isNullOrBlank()) return
            miniPlayerOwner = owner
            resumeRequested = true
            updateActivity()
            if (active) controller.play()
        } else {
            controller.pause()
            resumeRequested = false
            if (miniPlayerOwner === owner) {
                miniPlayerOwner = null
                updateActivity()
            }
        }
    }

    /** 原子交接前台宿主与可见影片（例如主界面 <-> 悬浮小窗），交接瞬间不误触发暂停。 */
    fun acquireHost(owner: Any, movieId: String) {
        hostOwner = owner
        foregroundOwner = owner
        visibleOwner = owner
        visibleMovieId = movieId
        updateActivity()
    }

    /** 原子释放当前宿主与可见状态（例如关闭悬浮小窗）。 */
    fun releaseHost(owner: Any) {
        var changed = false
        if (hostOwner === owner) { foregroundOwner = null; changed = true }
        if (visibleOwner === owner) { visibleOwner = null; visibleMovieId = null; changed = true }
        if (miniPlayerOwner === owner) { miniPlayerOwner = null; changed = true }
        if (changed) updateActivity()
    }

    /** 输入：销毁的宿主身份；输出：解除旧画布，迟到的旧宿主不能影响新宿主。 */
    fun detachHost(owner: Any) {
        if (hostOwner !== owner) return
        foregroundOwner = null
        if (visibleOwner === owner) { visibleOwner = null; visibleMovieId = null }
        if (miniPlayerOwner === owner) miniPlayerOwner = null
        updateActivity()
        controller.detachSurface()
        hostOwner = null
    }

    @Volatile var confirmedPositionMillis: Long = Playback.Start
        private set
    @Volatile var pendingSeekMillis: Long? = null
        private set

    fun recordSeekIntent(positionMillis: Long) {
        val target = positionMillis.coerceAtLeast(Playback.Start)
        pendingSeekMillis = target
        confirmedPositionMillis = target
        controller.seek(target)
    }

    /** 输入：影片/线路/集数/地址与初始进度；输出：相同媒体直接复用，换集换源才重新准备。 */
    fun ensurePlayback(media: RetainedPlayback, durationMillis: Long, startMillis: Long, forcePlay: Boolean = false) {
        // 用户再次主动进入或恢复播放时解除删除抑制，允许重新记录新的观看进度。
        suppressedHistoryKey = null
        // 地址或请求头变化需要重新回源，解析完成前的空地址保留画布和待续播位置。
        if (selection == media) {
            if (forcePlay && media.url.isNotBlank()) {
                resumeRequested = true
                if (desiredActive()) {
                    active = true
                    cancelIdleCleanup()
                    controller.play()
                    return
                }
            }
            updateActivity()
            return
        }
        val previousMovieId = selection?.movieId
        ticketCheckedKey = null
        selection = media
        if (shouldResetVolumeBoostForMovieChange(previousMovieId, media.movieId)) {
            controller.setVolumeBoost(VolumeBoostSpec.Default)
        }
        confirmedPositionMillis = startMillis.coerceAtLeast(Playback.Start)
        pendingSeekMillis = startMillis.takeIf { it > Playback.Start }
        resumeRequested = media.url.isNotBlank()
        active = desiredActive()
        cancelIdleCleanup()
        controller.setDataSource(media.url, startMillis, media.key, media.headers)
        val savedSpeed = MoviePlaybackSettings(appContext, media.movieId).speed
        if (controller.speed != savedSpeed) controller.setSpeed(savedSpeed)
        controller.prepare(durationMillis, startMillis)
        if (active && resumeRequested) controller.play()
        if (!active) { controller.pause(); scheduleIdleCleanup() }
    }

    /** 每次采样让控制器重估安全余量；同 URL 的失败也允许经过退避后重试。 */
    fun preload(media: RetainedPlayback) {
        if (!active || SystemClock.uptimeMillis() < preloadBlockedUntil) return
        controller.preload(media.url, media.key, media.headers)
    }

    /** 用户主动删除或清空历史后，阻止后台/退页生命周期把当前驻留的旧播放会话回写进历史。 */
    fun suppressHistoryForDeleted(movieId: String?) {
        val current = selection ?: return
        if (movieId == null || current.movieId == movieId) {
            suppressedHistoryKey = current.key
        }
    }

    /** 输入：历史仓库及可选页面媒体身份；输出：只写当前实例的确认进度，避免旧页覆盖新集。 */
    fun saveProgress(repository: MovieRepository, expectedKey: String? = null) {
        val current = selection ?: return
        if (suppressedHistoryKey == current.key) return
        if (expectedKey != null && expectedKey != current.key) return
        val position = controller.getPosition().also { pos ->
            if (pos > Playback.Start) {
                confirmedPositionMillis = pos
                pendingSeekMillis = null
            }
        }
        val duration = controller.getDuration()
        if (current.url.isNotBlank() && duration > Playback.Start && position > Playback.Start) {
            val record = WatchHistory(current.movieId, current.episode, position, duration,
                System.currentTimeMillis(), routeId = current.routeId)
            // Keep the mode on the loaded media so a late save during a transition uses its original journal.
            if (current.replay) (repository as? TvBoxMovieRepository)?.replayJournal?.save(record)
            else repository.saveHistory(record)
        }
    }

    /** 输入：系统内存级别；输出：优先释放预载，仅真正紧张且离页时提前回收当前解码器。 */
    fun trimMemory(level: Int) {
        val critical = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL || level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || critical || level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            controller.trimRetainedResources(critical && !active)
            // 活跃页面轮询也不能立即重建刚因内存紧张回收的下一集实例。
            preloadBlockedUntil = SystemClock.uptimeMillis() + PlaybackRetention.MemoryTrimBlockMillis
        }
    }

    private fun desiredActive(): Boolean {
        val fg = foregroundOwner ?: return false
        val pageVisible = fg === visibleOwner && visibleMovieId == selection?.movieId
        val miniPlaying = fg === miniPlayerOwner && selection?.url?.isNotBlank() == true
        return pageVisible || miniPlaying
    }

    /** 输入：宿主与页面可见性；输出：重复离页不会把第一次保存的播放意愿覆盖成暂停。 */
    private fun updateActivity() {
        val next = desiredActive()
        if (next == active) return
        active = next
        if (next) {
            suppressedHistoryKey = null
            cancelIdleCleanup()
            if (resumeRequested) controller.play()
        } else {
            resumeRequested = controller.playbackRequested
            controller.pause()
            scheduleIdleCleanup()
        }
    }

    private fun scheduleIdleCleanup() {
        cancelIdleCleanup()
        handler.postDelayed(releaseNext, PlaybackRetention.PreloadIdleMillis)
        handler.postDelayed(releaseCurrent, PlaybackRetention.PlayerIdleMillis)
    }

    private fun cancelIdleCleanup() {
        handler.removeCallbacks(releaseNext)
        handler.removeCallbacks(releaseCurrent)
    }

    companion object {
        @Volatile private var instance: PlaybackSession? = null
        /** 输入：任意 Context；输出：仅使用 applicationContext 的进程内最近播放会话。 */
        fun get(context: Context): PlaybackSession = instance ?: synchronized(this) {
            instance ?: PlaybackSession(context.applicationContext).also { instance = it }
        }
    }
}
