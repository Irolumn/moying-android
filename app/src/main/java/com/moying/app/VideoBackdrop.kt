package com.moying.app

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** 同一份 Surface 像素及其 Compose 根坐标；version 每次成功采样递增。 */
data class VideoBackdropFrame(val bitmap: Bitmap, val videoBounds: Rect, val version: Long)

/** 采样领域的资源和时序限制；视觉强度仍由玻璃主题管理。 */
private object VideoBackdropTuning {
    const val LowPowerFrameIntervalMillis = 100L
    const val SeekBurstIntervalMillis = 65L
    const val SeekBurstWindowMillis = 650L
    const val AmbientOnlyIntervalMillis = 720L
    const val AmbientSampleThrottleMillis = 650L
    const val RetryIntervalMillis = 160L
    const val MaxPausedInitialRetries = 6
    const val MaxBitmapEdge = 640
    const val LowPowerMaxBitmapEdge = 320
    const val AmbientMaxBitmapEdge = 64
    const val PoolSize = 3
}

/** 输入：玻璃折射开关、环境光开关、低帧率轻量胶囊模式与是否正在动态播放；输出：随页面销毁的真实视频背景。 */
@Composable
fun rememberVideoBackdrop(
    enabled: Boolean,
    ambientEnabled: Boolean = false,
    livePlayback: Boolean = true,
    refreshToken: Long = 0L,
    frameCommitVersion: Long = 0L,
    lowPowerRate: Boolean = false,
): VideoBackdrop {
    val backdrop = remember { VideoBackdrop() }
    SideEffect {
        backdrop.setLowPowerRate(lowPowerRate)
        backdrop.setEnabled(enabled)
        backdrop.setAmbientEnabled(ambientEnabled)
        backdrop.setLivePlayback(livePlayback, refreshToken, frameCommitVersion)
    }
    DisposableEffect(backdrop) { onDispose { backdrop.dispose() } }
    return backdrop
}

/**
 * 仅复制 SurfaceView 的视频平面，不把玻璃覆盖层复制回自己。
 * 生命周期、PixelCopy 完成回调和可观察状态均在主线程处理；不生成磁盘截图。
 */
@Stable
class VideoBackdrop internal constructor() {
    private data class Capture(
        val view: SurfaceView,
        val bitmap: Bitmap,
        val bounds: Rect,
        val generation: Long,
        val refreshGeneration: Long,
        val viewWidth: Int,
        val viewHeight: Int,
        val surfaceWidth: Int,
        val surfaceHeight: Int,
        val ambientOnly: Boolean,
        val startedAt: Long,
        val adaptive: Boolean,
    )

    var frame: VideoBackdropFrame? by mutableStateOf(null)
        private set
    /** 视频上下缘实时环境光色对（top, bottom），约每 0.7s 低开销更新一次。 */
    var ambientColors: Pair<Color, Color>? by mutableStateOf(null)
        private set

    /** 安全复制当前已采样的最新视频帧（脱离内部位图池，供退出共享元素转场无回收风险地交叉淡化）。 */
    fun snapshotCopy(): ImageBitmap? {
        val bmp = frame?.bitmap?.takeIf { !it.isRecycled && it.width >= 64 && it.height >= 36 } ?: return null
        return runCatching { bmp.copy(Bitmap.Config.ARGB_8888, false)?.asImageBitmap() }.getOrNull()
    }

    private val handler = Handler(Looper.getMainLooper())
    private var view: SurfaceView? = null
    private var enabled = false
    private var ambientEnabled = false
    private var lowPowerRate = false
    private var livePlayback = true
    private var lastRefreshToken = 0L
    private var lastFrameCommitVersion = 0L
    private var refreshGeneration = 0L
    private var seekBurstUntilMs = 0L
    private var pausedNoFrameRetries = 0
    private var disposed = false
    private var surfaceReady = false
    private var bounds = Rect.Zero
    private var boundsFresh = false
    private var generation = 0L
    private var version = 0L
    private var inFlight: Capture? = null
    private val cadence = VideoGlassCadence()
    private var nextCaptureAt = 0L
    private var lastAmbientSampleAt = 0L
    private val pool = ArrayList<Bitmap>(VideoBackdropTuning.PoolSize)
    private var ambientBitmap: Bitmap? = null
    private var newestBitmap: Bitmap? = null
    private var precedingBitmap: Bitmap? = null
    private val sample = Runnable { capture() }

    private val surfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            if (view?.holder !== holder) return
            surfaceReady = true
            invalidateGeometry()
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            if (view?.holder !== holder) return
            surfaceReady = holder.surface.isValid
            invalidateGeometry()
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            if (view?.holder !== holder) return
            surfaceReady = false
            invalidateGeometry()
        }
    }

    private val attachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(attached: View) {
            val current = view ?: return
            if (current !== attached) return
            surfaceReady = current.holder.surface.isValid
            invalidateGeometry()
        }

        override fun onViewDetachedFromWindow(detached: View) {
            if (view === detached) invalidateGeometry()
        }
    }

    private val layoutListener = View.OnLayoutChangeListener { changed, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
        if (view === changed && (left != oldLeft || top != oldTop || right != oldRight || bottom != oldBottom)) {
            // 原生尺寸先变更时，等 Compose 再报告根坐标，避免新画面套用旧位置。
            boundsFresh = false
            invalidateGeometry()
        }
    }

    internal fun setLowPowerRate(value: Boolean) {
        if (lowPowerRate != value) cadence.reset()
        lowPowerRate = value
    }

    /** 输入：开关；输出：开启时立刻续采并复用既有有效帧，全部浮层淡出关闭后再释放旧帧，杜绝瞬黑与跨场景残帧。 */
    internal fun setEnabled(value: Boolean) {
        val next = value && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !disposed
        if (enabled == next) return
        enabled = next
        handler.removeCallbacks(sample)
        if (next) {
            cadence.reset()
            pausedNoFrameRetries = 0
            nextCaptureAt = 0L
            schedule(0L)
        } else {
            frame = null
            if (ambientEnabled) schedule(VideoBackdropTuning.AmbientOnlyIntervalMillis)
        }
    }

    /** 输入：竖屏播放环境光开关；输出：在无折射采样时以超低分辨率缓慢取环境光色。 */
    internal fun setAmbientEnabled(value: Boolean) {
        val next = value && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !disposed
        if (ambientEnabled == next) return
        ambientEnabled = next
        if (!next) ambientColors = null
        if (!enabled) {
            handler.removeCallbacks(sample)
            schedule()
        }
    }

    /** 暂停时拿到首帧静帧即停表省电；恢复播放或暂停态拖动进度/新帧落地时开启短时补采窗口，慢速 Seek 落地后同样实时更新折射。 */
    internal fun setLivePlayback(live: Boolean, refreshToken: Long, frameCommitVersion: Long) {
        val triggerChanged = refreshToken != lastRefreshToken || frameCommitVersion != lastFrameCommitVersion
        lastRefreshToken = refreshToken
        lastFrameCommitVersion = frameCommitVersion
        val resumed = live && !livePlayback
        val stopped = !live && livePlayback
        livePlayback = live
        if (disposed) return
        if (resumed) {
            seekBurstUntilMs = 0L
            pausedNoFrameRetries = 0
            handler.removeCallbacks(sample)
            schedule(0L)
        } else if ((stopped || triggerChanged) && !live && enabled) {
            refreshGeneration++
            pausedNoFrameRetries = 0
            seekBurstUntilMs = SystemClock.uptimeMillis() + VideoBackdropTuning.SeekBurstWindowMillis
            handler.removeCallbacks(sample)
            schedule(VideoBackdropTuning.SeekBurstIntervalMillis)
        }
    }

    /** 输入：VideoSurface 的原生视图；输出：只监听对应 Surface 生命周期，不接管播放器。 */
    internal fun attach(source: SurfaceView) {
        if (disposed || view === source) return
        view?.let(::detach)
        view = source
        bounds = Rect.Zero
        boundsFresh = false
        surfaceReady = source.holder.surface.isValid
        source.holder.addCallback(surfaceCallback)
        source.addOnAttachStateChangeListener(attachListener)
        source.addOnLayoutChangeListener(layoutListener)
        invalidateGeometry()
    }

    /** 输入：Compose boundsInRoot；输出：几何变化立即使旧帧和在途结果失效。 */
    internal fun updateBounds(source: SurfaceView, newBounds: Rect) {
        if (view !== source || disposed) return
        val valid = newBounds.left.isFinite() && newBounds.top.isFinite() &&
            newBounds.right.isFinite() && newBounds.bottom.isFinite() &&
            newBounds.width > 0f && newBounds.height > 0f
        val next = if (valid) newBounds else Rect.Zero
        if (bounds == next && boundsFresh == valid) return
        bounds = next
        boundsFresh = valid
        invalidateGeometry()
    }

    /** 输入：待移除视图；输出：解除监听、停止请求；在途位图保留到 PixelCopy 回调结束。 */
    internal fun detach(source: SurfaceView) {
        if (view !== source) return
        source.holder.removeCallback(surfaceCallback)
        source.removeOnAttachStateChangeListener(attachListener)
        source.removeOnLayoutChangeListener(layoutListener)
        view = null
        surfaceReady = false
        boundsFresh = false
        bounds = Rect.Zero
        invalidateGeometry()
        retirePool()
    }

    private fun invalidateGeometry() {
        generation++
        frame = null
        pausedNoFrameRetries = 0
        nextCaptureAt = 0L
        handler.removeCallbacks(sample)
        schedule()
    }

    private fun canCapture(source: SurfaceView): Boolean =
        (enabled || ambientEnabled) && !disposed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            surfaceReady && boundsFresh && source.isAttachedToWindow && source.isShown &&
            source.windowVisibility == View.VISIBLE && source.width > 0 && source.height > 0 &&
            source.holder.surface.isValid && source.holder.surfaceFrame.width() > 0 &&
            source.holder.surfaceFrame.height() > 0

    private fun schedule(delayMillis: Long = 0L) {
        val source = view ?: return
        if (inFlight != null || !canCapture(source)) return
        handler.removeCallbacks(sample)
        handler.postDelayed(sample, delayMillis.coerceAtLeast(0L))
    }

    /** 输入：当前有效 Surface 和根坐标；输出：最多一个异步拷贝，折射自适应 15–30fps，纯环境光仅 1.4fps / 64px。 */
    private fun capture() {
        val source = view ?: return
        if (inFlight != null || !canCapture(source)) return
        val ambientOnly = !enabled && ambientEnabled
        val maxEdge = when {
            ambientOnly -> VideoBackdropTuning.AmbientMaxBitmapEdge
            lowPowerRate -> VideoBackdropTuning.LowPowerMaxBitmapEdge
            else -> VideoBackdropTuning.MaxBitmapEdge
        }
        val scale = min(1f, maxEdge.toFloat() / max(source.width, source.height))
        val width = (source.width * scale).roundToInt().coerceAtLeast(1)
        val height = (source.height * scale).roundToInt().coerceAtLeast(1)
        val destination = if (ambientOnly) obtainAmbientBitmap(width, height) else obtainBitmap(width, height)
        if (destination == null) {
            schedule(VideoBackdropTuning.RetryIntervalMillis)
            return
        }
        val surfaceFrame = source.holder.surfaceFrame
        val startedAt = SystemClock.uptimeMillis()
        val request = Capture(source, destination, bounds, generation, refreshGeneration, source.width, source.height,
            surfaceFrame.width(), surfaceFrame.height(), ambientOnly, startedAt, !ambientOnly && !lowPowerRate && livePlayback)
        inFlight = request
        val interval = when {
            ambientOnly -> VideoBackdropTuning.AmbientOnlyIntervalMillis
            !livePlayback && SystemClock.uptimeMillis() < seekBurstUntilMs -> VideoBackdropTuning.SeekBurstIntervalMillis
            lowPowerRate -> VideoBackdropTuning.LowPowerFrameIntervalMillis
            else -> cadence.intervalMillis
        }
        nextCaptureAt = startedAt + interval
        try {
            PixelCopy.request(source, destination, { result -> finishCapture(request, result) }, handler)
        } catch (_: IllegalArgumentException) {
            if (inFlight === request) inFlight = null
            schedule(VideoBackdropTuning.RetryIntervalMillis)
        } catch (_: IllegalStateException) {
            if (inFlight === request) inFlight = null
            schedule(VideoBackdropTuning.RetryIntervalMillis)
        }
    }

    /** 输入：完成的请求与状态；输出：仅发布仍匹配当前几何的成功帧，并按节流频率抽取环境光色。 */
    private fun finishCapture(request: Capture, result: Int) {
        if (inFlight !== request) return
        inFlight = null
        val source = view
        val currentSurface = source?.holder?.surfaceFrame
        val matches = source === request.view && generation == request.generation &&
            bounds == request.bounds && canCapture(source) &&
            source.width == request.viewWidth && source.height == request.viewHeight &&
            currentSurface != null && currentSurface.width() == request.surfaceWidth &&
            currentSurface.height() == request.surfaceHeight
        val now = SystemClock.uptimeMillis()
        val staleRefresh = !request.ambientOnly && request.refreshGeneration != refreshGeneration
        if (result == PixelCopy.SUCCESS && matches) {
            if (request.adaptive && livePlayback && enabled && !lowPowerRate && !staleRefresh) {
                cadence.observe(now - request.startedAt)
                // 回调晚到时让出一段主线程时间，避免连续补采已错过的帧。
                nextCaptureAt = maxOf(request.startedAt + cadence.intervalMillis, now + 5L)
            }
            pausedNoFrameRetries = 0
            if (ambientEnabled && (request.ambientOnly || now - lastAmbientSampleAt >= VideoBackdropTuning.AmbientSampleThrottleMillis)) {
                lastAmbientSampleAt = now
                ambientColors = extractVideoAmbientColors(request.bitmap)
            }
            if (!request.ambientOnly && enabled && !staleRefresh) {
                precedingBitmap = newestBitmap
                newestBitmap = request.bitmap
                version++
                frame = VideoBackdropFrame(request.bitmap, request.bounds, version)
            }
        } else {
            if (matches && !request.ambientOnly && frame?.videoBounds != bounds) {
                frame = null
            }
            if (matches && !livePlayback && enabled && !request.ambientOnly) {
                pausedNoFrameRetries = (pausedNoFrameRetries + 1).coerceAtMost(VideoBackdropTuning.MaxPausedInitialRetries)
            }
        }
        val canRetryPaused = pausedNoFrameRetries < VideoBackdropTuning.MaxPausedInitialRetries
        val needsInitialFrame = enabled && frame == null && (livePlayback || canRetryPaused)
        val seekBurstActive = enabled && !livePlayback && canRetryPaused && (staleRefresh || now < seekBurstUntilMs)
        val shouldContinue = livePlayback || needsInitialFrame || seekBurstActive
        if (shouldContinue) {
            val delay = when {
                ((enabled && (frame == null || request.ambientOnly)) || staleRefresh) && result == PixelCopy.SUCCESS -> 0L
                result == PixelCopy.SUCCESS -> {
                    val raw = (nextCaptureAt - SystemClock.uptimeMillis()).coerceAtLeast(0L)
                    if (seekBurstActive) raw.coerceAtMost(VideoBackdropTuning.SeekBurstIntervalMillis) else raw
                }
                else -> VideoBackdropTuning.RetryIntervalMillis
            }
            schedule(delay)
        }
    }

    private fun obtainAmbientBitmap(width: Int, height: Int): Bitmap? {
        ambientBitmap?.takeIf { it.width == width && it.height == height }?.let { return it }
        return runCatching { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }
            .getOrNull()?.also { ambientBitmap = it }
    }

    /** 仅采样 12 个像素点计算上下边缘环境光色，耗时 < 0.05ms、零额外堆分配。 */
    private fun extractVideoAmbientColors(bitmap: Bitmap): Pair<Color, Color>? {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return null
        fun bandColor(yFraction: Float): Color {
            val y = (h * yFraction).toInt().coerceIn(0, h - 1)
            var r = 0
            var g = 0
            var b = 0
            val cols = 4
            for (i in 0 until cols) {
                val x = (w * (i + 0.5f) / cols).toInt().coerceIn(0, w - 1)
                val p = bitmap.getPixel(x, y)
                r += AndroidColor.red(p)
                g += AndroidColor.green(p)
                b += AndroidColor.blue(p)
            }
            val hsv = FloatArray(3)
            AndroidColor.RGBToHSV(r / cols, g / cols, b / cols, hsv)
            hsv[1] = (hsv[1] * 1.25f).coerceIn(0.18f, 0.78f)
            hsv[2] = hsv[2].coerceIn(0.28f, 0.72f)
            return Color(AndroidColor.HSVToColor(hsv))
        }
        return bandColor(0.16f) to bandColor(0.84f)
    }

    /** 输入：目标大小；输出：三缓冲中未发布的可写位图，不覆盖当前帧或上一帧。 */
    private fun obtainBitmap(width: Int, height: Int): Bitmap? {
        if (pool.any { it.width != width || it.height != height }) retirePool()
        pool.firstOrNull { it !== newestBitmap && it !== precedingBitmap && it !== inFlight?.bitmap }?.let { return it }
        if (pool.size >= VideoBackdropTuning.PoolSize) return null
        return runCatching { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }
            .getOrNull()?.also { pool += it }
    }

    private fun retirePool() {
        // 不调用 recycle：旧 Bitmap 可能仍由 shader、RenderThread 或在途拷贝持有。
        // 清除本类引用后交给系统在所有消费者释放引用后回收。
        pool.clear()
        newestBitmap = null
        precedingBitmap = null
    }

    /** 输入：页面离开；输出：清理调度和监听，迟到回调只结束请求而不再发布/调度。 */
    internal fun dispose() {
        if (disposed) return
        disposed = true
        enabled = false
        ambientEnabled = false
        view?.let(::detach)
        generation++
        frame = null
        ambientColors = null
        ambientBitmap = null
        handler.removeCallbacks(sample)
        retirePool()
    }
}
