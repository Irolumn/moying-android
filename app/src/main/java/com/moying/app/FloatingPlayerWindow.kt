package com.moying.app

import android.content.Context
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Choreographer
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.Surface
import android.view.TextureView
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.graphics.PathParser
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.roundToLong

private object FloatingWindowSpec {
    const val PrefFile = "moying-playback"
    const val WidthDpKey = "floating-window-width-dp"
    const val CornerRadiusDp = 18f
    const val EarTabWidthDp = 36f
    const val EarTabHeightDp = 72f
    const val MinWidthDp = 176f
    const val DefaultWidthFraction = 0.64f
    const val MaxWidthMarginDp = 20f
    const val MaxHeightFraction = 0.56f
    const val EdgeInsetDp = 10f
    const val PollIntervalMillis = 350L
    const val ControlsAutoHideMillis = 3_500L
    const val HistorySaveIntervalMillis = 5_000L
    const val SeekDeltaMillis = 10_000L
    val SpeedCycle = listOf(1.0f, 1.25f, 1.5f, 2.0f)
}

/** 判断悬浮小窗拖出屏幕左/右边缘是否达到贴边收起听剧阈值：-1=左耳标，+1=右耳标，0=常规吸附。 */
internal fun shouldDockFloatingToEdge(
    windowX: Int,
    windowWidth: Int,
    screenLeft: Int,
    screenRight: Int,
): Int {
    if (windowWidth <= 0) return 0
    val threshold = windowWidth * 0.42f
    val hiddenLeft = screenLeft - windowX
    val hiddenRight = (windowX + windowWidth) - screenRight
    return when {
        hiddenLeft >= threshold -> -1
        hiddenRight >= threshold -> 1
        else -> 0
    }
}

/** 悬浮小窗内循环倍速档位：1× → 1.25× → 1.5× → 2× → 1×。 */
internal fun nextFloatingSpeed(currentSpeed: Float): Float {
    val cycle = FloatingWindowSpec.SpeedCycle
    val idx = cycle.indexOfFirst { abs(it - currentSpeed) < 0.05f }
    return if (idx < 0) cycle.first() else cycle[(idx + 1) % cycle.size]
}

internal fun formatFloatingSpeedLabel(speed: Float): String = when {
    abs(speed - 1f) < 0.05f -> "1×"
    abs(speed - 1.25f) < 0.05f -> "1.25×"
    abs(speed - 1.5f) < 0.05f -> "1.5×"
    abs(speed - 2f) < 0.05f -> "2×"
    else -> "${String.format(java.util.Locale.US, "%.1f", speed).removeSuffix(".0")}×"
}

/**
 * 自绘液态玻璃悬浮小窗：
 * - 基于 TextureView + TYPE_APPLICATION_OVERLAY，圆角裁剪与缩放拖拽零撕裂；
 * - 支持整窗拖动、双指捏合缩放、右下角拖拽自由调大小（记忆尺寸）；
 * - 内置液态玻璃浮层控制：播放/暂停、快退/快进 10 秒、可拖动进度滑块、返回应用与关闭。
 */
internal object FloatingPlayerWindow {
    var isShowing by mutableStateOf(false)
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var activeSessionView: FloatingWindowController? = null

    fun canDraw(context: Context): Boolean = Settings.canDrawOverlays(context)

    fun show(
        context: Context,
        session: PlaybackSession,
        repository: MovieRepository,
        movieId: String,
        title: String,
        videoAspect: Float,
        accentColor: Int,
        onExpand: () -> Unit,
    ): Boolean {
        val appContext = context.applicationContext
        if (!canDraw(appContext)) return false
        dismiss(keepPlayback = true)
        val controller = FloatingWindowController(
            context = appContext,
            session = session,
            repository = repository,
            movieId = movieId,
            title = title,
            initialAspect = videoAspect,
            accentColor = accentColor,
            onExpand = onExpand,
            onClosed = {
                if (activeSessionView === it) {
                    activeSessionView = null
                    isShowing = false
                }
            },
        )
        return if (controller.attach()) {
            activeSessionView = controller
            isShowing = true
            true
        } else {
            false
        }
    }

    fun dismiss(keepPlayback: Boolean) {
        val current = activeSessionView ?: run {
            isShowing = false
            return
        }
        activeSessionView = null
        isShowing = false
        if (Looper.myLooper() == Looper.getMainLooper()) {
            current.detach(keepPlayback)
        } else {
            handler.post { current.detach(keepPlayback) }
        }
    }
}

private class FloatingWindowController(
    private val context: Context,
    private val session: PlaybackSession,
    private val repository: MovieRepository,
    private val movieId: String,
    private val title: String,
    initialAspect: Float,
    private val accentColor: Int,
    private val onExpand: () -> Unit,
    private val onClosed: (FloatingWindowController) -> Unit,
) {
    private val owner = Any()
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private var videoAspect = initialAspect.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.55f, 2.35f) ?: Theme.Size.VideoAspect
    private var attached = false
    private var controlsVisible = true
    private var activeSurface: Surface? = null
    private var springFrameCallback: Choreographer.FrameCallback? = null
    private var velocityTracker: VelocityTracker? = null
    private var lastSavedAt = SystemClock.elapsedRealtime()
    private var keepingScreenOn = false
    private var dockedSide = 0 // -1=左贴边听剧耳标，+1=右贴边，0=常规视频小窗
    private var undockedWidthPx = 0
    private var undockedHeightPx = 0

    private lateinit var params: WindowManager.LayoutParams
    private lateinit var root: FloatingGlassFrame
    private lateinit var textureView: TextureView
    private lateinit var controlsOverlay: FrameLayout
    private lateinit var centerRow: LinearLayout
    private lateinit var titleView: TextView
    private lateinit var speedButton: GlassCircleTextButton
    private lateinit var muteButton: GlassCircleIconButton
    private lateinit var playButton: GlassCircleIconButton
    private lateinit var rewindButton: GlassCircleTextButton
    private lateinit var forwardButton: GlassCircleTextButton
    private lateinit var nextButton: GlassCircleIconButton
    private lateinit var subtitleView: TextView
    private lateinit var errorOverlay: LinearLayout
    private lateinit var errorTextView: TextView
    private lateinit var earTabView: FloatingEarTabView
    private lateinit var bufferingSpinner: ProgressBar
    private lateinit var seekSlider: FloatingSeekSlider
    private lateinit var timeView: TextView
    private lateinit var sizeBadge: TextView
    private var lastAutoNextKey: String? = null

    private val autoHideTask = Runnable { setControlsVisible(false, animated = true) }
    private val pollTask = object : Runnable {
        override fun run() {
            if (!attached) return
            syncPlaybackState()
            handler.postDelayed(this, FloatingWindowSpec.PollIntervalMillis)
        }
    }

    private fun dp(value: Float): Int = (value * density).roundToInt()
    private fun dpF(value: Float): Float = value * density

    private data class SafeScreenBounds(
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    ) {
        val width: Int get() = (right - left).coerceAtLeast(1)
        val height: Int get() = (bottom - top).coerceAtLeast(1)
    }

    private fun screenBounds(): SafeScreenBounds {
        val edge = dp(FloatingWindowSpec.EdgeInsetDp)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val bounds = metrics.bounds
            val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            SafeScreenBounds(
                left = bounds.left + insets.left + edge,
                top = bounds.top + insets.top + edge,
                right = bounds.right - insets.right - edge,
                bottom = bounds.bottom - insets.bottom - edge,
            )
        } else {
            val dm = context.resources.displayMetrics
            SafeScreenBounds(
                left = edge,
                top = dp(32f),
                right = dm.widthPixels - edge,
                bottom = dm.heightPixels - dp(48f),
            )
        }
    }

    private fun widthLimits(bounds: SafeScreenBounds): Pair<Int, Int> {
        val minW = dp(FloatingWindowSpec.MinWidthDp).coerceAtMost(bounds.width)
        val maxByWidth = (bounds.width - dp(FloatingWindowSpec.MaxWidthMarginDp - FloatingWindowSpec.EdgeInsetDp * 2)).coerceAtLeast(minW)
        val maxByHeight = (bounds.height * FloatingWindowSpec.MaxHeightFraction * videoAspect).roundToInt().coerceAtLeast(minW)
        val maxW = minOf(maxByWidth, maxByHeight).coerceAtLeast(minW)
        return minW to maxW
    }

    private fun readSavedWidthPx(bounds: SafeScreenBounds): Int {
        val (minW, maxW) = widthLimits(bounds)
        val savedDp = context.getSharedPreferences(FloatingWindowSpec.PrefFile, Context.MODE_PRIVATE)
            .getFloat(FloatingWindowSpec.WidthDpKey, -1f)
        val preferred = if (savedDp > 0f) dp(savedDp) else {
            val shortEdge = minOf(bounds.width, bounds.height)
            (shortEdge * FloatingWindowSpec.DefaultWidthFraction).roundToInt()
        }
        return preferred.coerceIn(minW, maxW)
    }

    private fun saveWidthPx(widthPx: Int) {
        val widthDp = widthPx / density
        context.getSharedPreferences(FloatingWindowSpec.PrefFile, Context.MODE_PRIVATE)
            .edit().putFloat(FloatingWindowSpec.WidthDpKey, widthDp).apply()
    }

    fun attach(): Boolean {
        val bounds = screenBounds()
        val initialWidth = readSavedWidthPx(bounds)
        val initialHeight = (initialWidth / videoAspect).roundToInt().coerceAtLeast(dp(100f))

        params = WindowManager.LayoutParams(
            initialWidth,
            initialHeight,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = (bounds.right - initialWidth).coerceAtLeast(bounds.left)
            y = (bounds.top + dp(72f)).coerceIn(bounds.top, (bounds.bottom - initialHeight).coerceAtLeast(bounds.top))
        }

        buildViewHierarchy()

        // 先成功挂载悬浮窗视图再交接会话宿主；若 addView 失败，主界面原宿主保持完好不停播。
        val added = runCatching {
            windowManager.addView(root, params)
            true
        }.getOrDefault(false)
        if (!added) {
            return false
        }
        attached = true
        session.acquireHost(owner, movieId)
        updateResponsiveControls(initialWidth)
        syncPlaybackState()
        scheduleAutoHide()
        handler.postDelayed(pollTask, FloatingWindowSpec.PollIntervalMillis)
        return true
    }

    fun detach(keepPlayback: Boolean) {
        if (!attached) return
        attached = false
        cancelSpringMotion()
        recycleVelocityTracker()
        handler.removeCallbacks(pollTask)
        handler.removeCallbacks(autoHideTask)
        val surface = activeSurface
        activeSurface = null
        if (!keepPlayback) {
            session.saveProgress(repository)
            session.controller.pause()
        }
        if (surface != null) {
            session.controller.detachOutputSurface(surface)
            runCatching { surface.release() }
        }
        runCatching { windowManager.removeViewImmediate(root) }
        if (!keepPlayback) {
            session.releaseHost(owner)
        }
        onClosed(this)
    }

    private fun buildViewHierarchy() {
        val cornerPx = dpF(FloatingWindowSpec.CornerRadiusDp)
        root = FloatingGlassFrame(context, cornerPx) {
            if (!attached) return@FloatingGlassFrame
            if (dockedSide != 0) {
                applyDockedEdgeLayout(dockedSide, params.y)
            } else {
                clampAndApplyLayout(params.width, params.height, params.x, params.y)
            }
        }.apply {
            setBackgroundColor(Color.BLACK)
            elevation = dpF(14f)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, cornerPx)
                }
            }
            clipToOutline = true
        }

        textureView = TextureView(context).apply {
            isOpaque = true
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(surfaceTexture: SurfaceTexture, width: Int, height: Int) {
                    if (!attached) return
                    val surface = Surface(surfaceTexture)
                    activeSurface = surface
                    session.controller.attachOutputSurface(surface)
                    syncPlaybackState()
                }

                override fun onSurfaceTextureSizeChanged(surfaceTexture: SurfaceTexture, width: Int, height: Int) = Unit

                override fun onSurfaceTextureDestroyed(surfaceTexture: SurfaceTexture): Boolean {
                    val surface = activeSurface
                    activeSurface = null
                    if (surface != null) {
                        session.controller.detachOutputSurface(surface)
                        runCatching { surface.release() }
                    }
                    return true
                }

                override fun onSurfaceTextureUpdated(surfaceTexture: SurfaceTexture) = Unit
            }
        }
        root.addView(textureView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
            Gravity.CENTER,
        ))
        updateTextureAspectLayout(params.width, params.height)

        // 轻量内嵌字幕叠加层（与控件解耦，收起控制栏时仍可见字幕）。
        subtitleView = TextView(context).apply {
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
            setShadowLayer(dpF(2.5f), 0f, dpF(1f), 0xE0000000.toInt())
            background = GradientDrawable().apply {
                cornerRadius = dpF(6f)
                setColor(0x78000000)
            }
            visibility = View.GONE
        }
        root.addView(subtitleView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL,
        ).apply {
            bottomMargin = dp(10f)
            marginStart = dp(12f)
            marginEnd = dp(12f)
        })

        controlsOverlay = FrameLayout(context).apply {
            alpha = 1f
            visibility = View.VISIBLE
        }
        // 顶部柔和护底渐变
        val topScrim = View(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x99000000.toInt(), 0x00000000),
            )
        }
        controlsOverlay.addView(topScrim, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            dp(48f),
            Gravity.TOP,
        ))
        // 底部柔和护底渐变
        val bottomScrim = View(context).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0xB8000000.toInt(), 0x00000000),
            )
        }
        controlsOverlay.addView(bottomScrim, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            dp(64f),
            Gravity.BOTTOM,
        ))

        // 顶部栏：标题 + 返回全屏 + 关闭
        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), dp(6f), dp(6f), dp(4f))
        }
        titleView = TextView(context).apply {
            text = title
            setTextColor(0xFFF5F7FB.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setShadowLayer(dpF(2f), 0f, dpF(1f), 0xAA000000.toInt())
        }
        topBar.addView(titleView, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = dp(6f)
        })
        speedButton = GlassCircleTextButton(context, formatFloatingSpeedLabel(session.controller.speed)).apply {
            contentDescription = "切换播放倍速"
            setOnClickListener {
                val next = nextFloatingSpeed(session.controller.speed)
                session.controller.setSpeed(next)
                setLabel(formatFloatingSpeedLabel(next))
                scheduleAutoHide()
            }
        }
        topBar.addView(speedButton, LinearLayout.LayoutParams(dp(34f), dp(34f)).apply { marginEnd = dp(6f) })
        muteButton = GlassCircleIconButton(
            context,
            if (session.controller.isMuted) Theme.IconPaths.VolumeMute else Theme.IconPaths.Volume,
            filled = false,
            iconSizeDp = 15f,
        ).apply {
            contentDescription = if (session.controller.isMuted) "取消静音" else "静音"
            setOnClickListener {
                val nextMuted = !session.controller.isMuted
                session.controller.setMuted(nextMuted)
                syncPlaybackState()
                scheduleAutoHide()
            }
        }
        topBar.addView(muteButton, LinearLayout.LayoutParams(dp(36f), dp(36f)).apply { marginEnd = dp(6f) })
        val expandBtn = GlassCircleIconButton(context, Theme.IconPaths.Fullscreen, filled = false, iconSizeDp = 15f).apply {
            contentDescription = "返回播放页"
            setOnClickListener {
                onExpand()
            }
        }
        topBar.addView(expandBtn, LinearLayout.LayoutParams(dp(36f), dp(36f)).apply { marginEnd = dp(6f) })
        val closeBtn = GlassCircleIconButton(context, Theme.IconPaths.Close, filled = false, iconSizeDp = 15f).apply {
            contentDescription = "关闭小窗"
            setOnClickListener { detach(keepPlayback = false) }
        }
        topBar.addView(closeBtn, LinearLayout.LayoutParams(dp(36f), dp(36f)))
        controlsOverlay.addView(topBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP,
        ))

        // 中央液态玻璃控制组：-10s / 播放暂停 / +10s / 下一集
        centerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        rewindButton = GlassCircleTextButton(context, "-10").apply {
            contentDescription = "快退 10 秒"
            setOnClickListener {
                seekByDelta(-FloatingWindowSpec.SeekDeltaMillis)
                scheduleAutoHide()
            }
        }
        centerRow.addView(rewindButton, LinearLayout.LayoutParams(dp(34f), dp(34f)).apply { marginEnd = dp(12f) })

        val playHolder = FrameLayout(context)
        playButton = GlassCircleIconButton(context, Theme.IconPaths.Pause, filled = false, iconSizeDp = 18f, strokeWidthDp = 1.2f).apply {
            contentDescription = "暂停或播放"
            setOnClickListener {
                val controller = session.controller
                if (controller.playbackRequested) {
                    controller.pause()
                    session.saveProgress(repository)
                } else {
                    controller.play()
                }
                syncPlaybackState()
                scheduleAutoHide()
            }
        }
        playHolder.addView(playButton, FrameLayout.LayoutParams(dp(42f), dp(42f), Gravity.CENTER))
        bufferingSpinner = ProgressBar(context).apply {
            isIndeterminate = true
            visibility = View.GONE
            indeterminateTintList = android.content.res.ColorStateList.valueOf(0xFFF5F7FB.toInt())
        }
        playHolder.addView(bufferingSpinner, FrameLayout.LayoutParams(dp(24f), dp(24f), Gravity.CENTER))
        centerRow.addView(playHolder, LinearLayout.LayoutParams(dp(42f), dp(42f)))

        forwardButton = GlassCircleTextButton(context, "+10").apply {
            contentDescription = "快进 10 秒"
            setOnClickListener {
                seekByDelta(FloatingWindowSpec.SeekDeltaMillis)
                scheduleAutoHide()
            }
        }
        centerRow.addView(forwardButton, LinearLayout.LayoutParams(dp(34f), dp(34f)).apply { marginStart = dp(12f) })
        nextButton = GlassCircleIconButton(context, Theme.IconPaths.Next, filled = true, iconSizeDp = 14f).apply {
            contentDescription = "下一集"
            setOnClickListener {
                advanceToNextEpisode()
                scheduleAutoHide()
            }
            visibility = View.GONE
        }
        centerRow.addView(nextButton, LinearLayout.LayoutParams(dp(34f), dp(34f)).apply { marginStart = dp(10f) })
        controlsOverlay.addView(centerRow, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER,
        ))

        // 底部交互进度滑块 + 右下角自由缩放手柄
        val bottomArea = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(dp(10f), 0, dp(2f), dp(4f))
        }
        val sliderColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        timeView = TextView(context).apply {
            text = "00:00 / 00:00"
            setTextColor(0xE6EDF3FF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            fontFeatureSettings = "tnum"
            setShadowLayer(dpF(2f), 0f, dpF(1f), 0xAA000000.toInt())
        }
        sliderColumn.addView(timeView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ))
        seekSlider = FloatingSeekSlider(
            context = context,
            accentColor = accentColor,
            onScrubStart = { handler.removeCallbacks(autoHideTask) },
            onScrubMove = { fraction ->
                val duration = session.controller.getDuration()
                if (duration > 0L) {
                    val preview = (duration * fraction.toDouble()).roundToLong().coerceIn(0L, duration)
                    timeView.text = "${formatTime(preview)} / ${formatTime(duration)}"
                }
            },
            onScrubEnd = { fraction ->
                val duration = session.controller.getDuration()
                if (duration > 0L) {
                    val target = (duration * fraction.toDouble()).roundToLong().coerceIn(0L, duration)
                    session.controller.seek(target)
                    session.saveProgress(repository)
                    timeView.text = "${formatTime(target)} / ${formatTime(duration)}"
                }
                scheduleAutoHide()
            },
        )
        sliderColumn.addView(seekSlider, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(26f),
        ))
        bottomArea.addView(sliderColumn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            bottomMargin = dp(2f)
            marginEnd = dp(12f)
        })

        val resizeHandle = ResizeGripView(context)
        attachResizeTouch(resizeHandle)
        bottomArea.addView(resizeHandle, LinearLayout.LayoutParams(dp(34f), dp(34f)))

        controlsOverlay.addView(bottomArea, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM,
        ))
        root.addView(controlsOverlay, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))

        // 报错与一键重试浮层（仅在播放异常时呈现，替代中央播控避免遮挡）
        errorOverlay = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            background = GradientDrawable().apply {
                cornerRadius = dpF(14f)
                setColor(0xC8101622.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x45FFFFFF)
            }
            visibility = View.GONE
        }
        errorTextView = TextView(context).apply {
            text = "播放连接中断"
            setTextColor(0xFFF5F7FB.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        errorOverlay.addView(errorTextView, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = dp(6f) })
        val retryBtn = TextView(context).apply {
            text = "重试播放"
            setTextColor(0xFFFFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(14f), dp(5f), dp(14f), dp(5f))
            background = GradientDrawable().apply {
                cornerRadius = dpF(16f)
                setColor(accentColor)
            }
            setOnClickListener {
                retryCurrentPlayback()
            }
        }
        errorOverlay.addView(retryBtn, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ))
        root.addView(errorOverlay, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER,
        ).apply {
            marginStart = dp(16f)
            marginEnd = dp(16f)
        })

        // 贴边听剧“微耳标”视图（拖入屏幕左/右边缘后折叠呈现，点击或向内拖回恢复视频小窗）
        earTabView = FloatingEarTabView(context, accentColor).apply {
            visibility = View.GONE
            contentDescription = "展开悬浮小窗"
        }
        attachEarTabTouch(earTabView)
        root.addView(earTabView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))

        // 缩放实时百分比 / 贴边听剧提示胶囊
        sizeBadge = TextView(context).apply {
            setTextColor(0xFFF5F7FB.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            typeface = Typeface.DEFAULT_BOLD
            setPadding(dp(10f), dp(4f), dp(10f), dp(4f))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dpF(20f)
                setColor(0xAA1F2A3B.toInt())
                setStroke(dp(1f).coerceAtLeast(1), 0x55FFFFFF)
            }
            visibility = View.GONE
        }
        root.addView(sizeBadge, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER_HORIZONTAL or Gravity.TOP,
        ).apply { topMargin = dp(10f) })

        attachWindowGestures()
    }

    private fun attachResizeTouch(handle: View) {
        var startRawX = 0f
        var startRawY = 0f
        var startWidth = 0
        handle.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    handler.removeCallbacks(autoHideTask)
                    startRawX = event.rawX
                    startRawY = event.rawY
                    startWidth = params.width
                    showSizeBadge(params.width)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - startRawX
                    val dy = (event.rawY - startRawY) * videoAspect
                    val delta = if (abs(dx) >= abs(dy)) dx else dy
                    val proposedWidth = (startWidth + delta).roundToInt()
                    applyWidthKeepingAnchor(proposedWidth, keepCenter = false)
                    showSizeBadge(params.width)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                    saveWidthPx(params.width)
                    sizeBadge.visibility = View.GONE
                    scheduleAutoHide()
                    true
                }
                else -> false
            }
        }
    }

    private fun attachWindowGestures() {
        var dragging = false
        var scaling = false
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var pinchStartWidth = 0
        var pinchStartSpan = 1f

        val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                setControlsVisible(!controlsVisible, animated = true)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                val controller = session.controller
                if (controller.playbackRequested) {
                    controller.pause()
                    session.saveProgress(repository)
                    setControlsVisible(true, animated = true)
                } else {
                    controller.play()
                }
                syncPlaybackState()
                scheduleAutoHide()
                return true
            }
        })

        val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                cancelSpringMotion()
                recycleVelocityTracker()
                scaling = true
                dragging = false
                pinchStartWidth = params.width
                pinchStartSpan = detector.currentSpan.coerceAtLeast(1f)
                handler.removeCallbacks(autoHideTask)
                showSizeBadge(params.width)
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                // 使用相对起点的累计双指跨度比，避免把单帧增量 scaleFactor 反复乘回起点宽度导致尺寸回弹。
                val cumulativeScale = if (pinchStartSpan > 1f && detector.currentSpan > 1f) {
                    detector.currentSpan / pinchStartSpan
                } else {
                    detector.scaleFactor
                }
                val targetWidth = (pinchStartWidth * cumulativeScale).roundToInt()
                applyWidthKeepingAnchor(targetWidth, keepCenter = true)
                showSizeBadge(params.width)
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                scaling = false
                saveWidthPx(params.width)
                sizeBadge.visibility = View.GONE
                scheduleAutoHide()
            }
        })

        root.setOnTouchListener { _, event ->
            scaleDetector.onTouchEvent(event)
            if (scaling || event.pointerCount > 1) {
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                    scaling = false
                    sizeBadge.visibility = View.GONE
                }
                return@setOnTouchListener true
            }
            gestureDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelSpringMotion()
                    recycleVelocityTracker()
                    velocityTracker = VelocityTracker.obtain()
                    addScreenEventToTracker(event)
                    dragging = false
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startX = params.x
                    startY = params.y
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    addScreenEventToTracker(event)
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                    }
                    if (dragging) {
                        val targetX = startX + dx
                        val targetY = startY + dy
                        applyRubberBandedDrag(
                            targetX = targetX,
                            targetY = targetY,
                        )
                        val bounds = screenBounds()
                        val dockPreview = shouldDockFloatingToEdge(params.x, params.width, bounds.left, bounds.right)
                        if (dockPreview != 0) {
                            sizeBadge.text = "松手贴边听剧"
                            sizeBadge.visibility = View.VISIBLE
                        } else if (sizeBadge.visibility == View.VISIBLE) {
                            sizeBadge.visibility = View.GONE
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    addScreenEventToTracker(event)
                    val (vx, vy) = computeReleaseVelocity()
                    recycleVelocityTracker()
                    sizeBadge.visibility = View.GONE
                    if (dragging) {
                        val bounds = screenBounds()
                        val dockSide = shouldDockFloatingToEdge(params.x, params.width, bounds.left, bounds.right)
                        if (dockSide != 0) {
                            dockToEdge(dockSide)
                        } else {
                            launchMomentumSnap(vx, vy)
                        }
                    }
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }

    private fun addScreenEventToTracker(event: MotionEvent) {
        val tracker = velocityTracker ?: return
        // WindowManager 移动会改变 View 局部坐标，必须喂给屏幕绝对坐标才能获得真实手速。
        val screenEvent = MotionEvent.obtain(event)
        try {
            screenEvent.setLocation(event.rawX, event.rawY)
            tracker.addMovement(screenEvent)
        } finally {
            screenEvent.recycle()
        }
    }

    private fun computeReleaseVelocity(): Pair<Float, Float> {
        val tracker = velocityTracker ?: return 0f to 0f
        tracker.computeCurrentVelocity(1000, 6_000f)
        return tracker.xVelocity to tracker.yVelocity
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun cancelSpringMotion() {
        springFrameCallback?.let { Choreographer.getInstance().removeFrameCallback(it) }
        springFrameCallback = null
    }

    /** 苹果橡皮筋软边界公式：拖出安全边距时渐进增加阻力，避免生硬撞墙感。 */
    private fun rubberBand(overshoot: Float, dimension: Float, constant: Float = 0.55f): Float {
        if (overshoot == 0f || dimension <= 0f) return 0f
        return (overshoot * dimension * constant) / (dimension + constant * abs(overshoot))
    }

    private fun applyRubberBandedDrag(targetX: Float, targetY: Float) {
        if (!attached) return
        val bounds = screenBounds()
        val maxX = (bounds.right - params.width).coerceAtLeast(bounds.left)
        val maxY = (bounds.bottom - params.height).coerceAtLeast(bounds.top)
        val clampedX = targetX.coerceIn(bounds.left.toFloat(), maxX.toFloat())
        val clampedY = targetY.coerceIn(bounds.top.toFloat(), maxY.toFloat())
        val overflowX = targetX - clampedX
        // 横向允许顺滑拖出边缘至半窗宽以上以触发贴边听剧，纵向保留柔和橡皮筋阻力。
        val maxSideOverflow = params.width * 0.58f
        val effectiveX = clampedX + (overflowX * 0.78f).coerceIn(-maxSideOverflow, maxSideOverflow)
        val effectiveY = clampedY + rubberBand(targetY - clampedY, bounds.height * 0.16f)
        params.x = effectiveX.roundToInt()
        params.y = effectiveY.roundToInt()
        runCatching { windowManager.updateViewLayout(root, params) }
    }

    private fun rawHorizontalEdges(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.left to bounds.right
        } else {
            0 to context.resources.displayMetrics.widthPixels
        }
    }

    private fun dockToEdge(side: Int) {
        if (!attached || side == 0) return
        cancelSpringMotion()
        handler.removeCallbacks(autoHideTask)
        undockedWidthPx = params.width
        undockedHeightPx = params.height
        dockedSide = side
        textureView.alpha = 0f
        controlsOverlay.visibility = View.GONE
        subtitleView.visibility = View.GONE
        errorOverlay.visibility = View.GONE
        sizeBadge.visibility = View.GONE
        earTabView.setDockSide(side)
        earTabView.setAudioState(
            playing = session.controller.isPlaying || session.controller.isBuffering,
            muted = session.controller.isMuted,
        )
        earTabView.visibility = View.VISIBLE
        val targetY = params.y + (undockedHeightPx - dp(FloatingWindowSpec.EarTabHeightDp)) / 2
        applyDockedEdgeLayout(side, targetY)
        syncPlaybackState()
    }

    private fun applyDockedEdgeLayout(side: Int, targetY: Int) {
        if (!attached) return
        val bounds = screenBounds()
        val (rawLeft, rawRight) = rawHorizontalEdges()
        val earW = dp(FloatingWindowSpec.EarTabWidthDp)
        val earH = dp(FloatingWindowSpec.EarTabHeightDp)
        params.width = earW
        params.height = earH
        params.x = if (side < 0) rawLeft else (rawRight - earW).coerceAtLeast(rawLeft)
        params.y = targetY.coerceIn(bounds.top, (bounds.bottom - earH).coerceAtLeast(bounds.top))
        runCatching { windowManager.updateViewLayout(root, params) }
    }

    private fun undockFromEdge() {
        if (!attached || dockedSide == 0) return
        val side = dockedSide
        dockedSide = 0
        earTabView.visibility = View.GONE
        textureView.alpha = 1f
        val bounds = screenBounds()
        val restoreW = undockedWidthPx.takeIf { it > 0 } ?: readSavedWidthPx(bounds)
        val restoreH = undockedHeightPx.takeIf { it > 0 } ?: (restoreW / videoAspect).roundToInt().coerceAtLeast(dp(96f))
        val targetX = if (side < 0) bounds.left else (bounds.right - restoreW).coerceAtLeast(bounds.left)
        val targetY = params.y - (restoreH - dp(FloatingWindowSpec.EarTabHeightDp)) / 2
        clampAndApplyLayout(restoreW, restoreH, targetX, targetY)
        setControlsVisible(true, animated = true)
        syncPlaybackState()
    }

    private fun attachEarTabTouch(view: View) {
        var downRawX = 0f
        var downRawY = 0f
        var startY = 0
        var movedVertically = false
        view.setOnTouchListener { _, event ->
            if (dockedSide == 0) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    startY = params.y
                    movedVertically = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    val inwardDrag = if (dockedSide < 0) dx else -dx
                    if (inwardDrag >= dp(26f) && abs(dx) > abs(dy)) {
                        undockFromEdge()
                        return@setOnTouchListener true
                    }
                    if (abs(dy) > touchSlop) {
                        movedVertically = true
                    }
                    if (movedVertically) {
                        applyDockedEdgeLayout(dockedSide, (startY + dy).roundToInt())
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!movedVertically) {
                        undockFromEdge()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun retryCurrentPlayback() {
        val current = session.selection
        val controller = session.controller
        if (current != null && current.url.isNotBlank()) {
            val resumeAt = controller.getPosition().coerceAtLeast(session.confirmedPositionMillis)
            val duration = controller.getDuration().coerceAtLeast(0L)
            controller.setDataSource(current.url, resumeAt, current.key, current.headers)
            controller.prepare(duration, resumeAt)
            controller.play()
        } else {
            controller.play()
        }
        syncPlaybackState()
        scheduleAutoHide()
    }

    private fun applyWidthKeepingAnchor(proposedWidth: Int, keepCenter: Boolean) {
        if (!attached) return
        val bounds = screenBounds()
        val (minW, maxW) = widthLimits(bounds)
        val newWidth = proposedWidth.coerceIn(minW, maxW)
        val newHeight = (newWidth / videoAspect).roundToInt().coerceAtLeast(dp(96f))
        val targetX = if (keepCenter) params.x + (params.width - newWidth) / 2 else params.x
        val targetY = if (keepCenter) params.y + (params.height - newHeight) / 2 else params.y
        clampAndApplyLayout(newWidth, newHeight, targetX, targetY)
    }

    private fun clampAndApplyLayout(width: Int, height: Int, targetX: Int, targetY: Int) {
        if (!attached) return
        val bounds = screenBounds()
        val (minW, maxW) = widthLimits(bounds)
        val clampedW = width.coerceIn(minW, maxW)
        val clampedH = (clampedW / videoAspect).roundToInt().coerceAtLeast(dp(96f))
        val maxX = (bounds.right - clampedW).coerceAtLeast(bounds.left)
        val maxY = (bounds.bottom - clampedH).coerceAtLeast(bounds.top)
        params.width = clampedW
        params.height = clampedH
        params.x = targetX.coerceIn(bounds.left, maxX)
        params.y = targetY.coerceIn(bounds.top, maxY)
        updateTextureAspectLayout(clampedW, clampedH)
        runCatching { windowManager.updateViewLayout(root, params) }
        updateResponsiveControls(clampedW)
    }

    /** 保持视频画布真实宽高比（2.35:1 电影在最小高度下优雅加黑边而非纵向拉长变形）。 */
    private fun updateTextureAspectLayout(containerW: Int, containerH: Int) {
        if (!::textureView.isInitialized || containerW <= 0 || containerH <= 0) return
        val aspect = videoAspect.coerceIn(0.55f, 2.35f)
        val fitW = minOf(containerW.toFloat(), containerH.toFloat() * aspect).roundToInt().coerceAtLeast(1)
        val fitH = (fitW / aspect).roundToInt().coerceIn(1, containerH)
        val lp = (textureView.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(fitW, fitH, Gravity.CENTER)
        if (lp.width != fitW || lp.height != fitH) {
            lp.width = fitW
            lp.height = fitH
            lp.gravity = Gravity.CENTER
            textureView.layoutParams = lp
        }
    }

    /** 依据松手速度投射落点，并以独立 X/Y 临界阻尼弹簧承接真实初速度（飞行中途随时可一把抓停打断）。 */
    private fun launchMomentumSnap(vx: Float, vy: Float) {
        if (!attached) return
        val bounds = screenBounds()
        val maxX = (bounds.right - params.width).coerceAtLeast(bounds.left)
        val maxY = (bounds.bottom - params.height).coerceAtLeast(bounds.top)
        val projectedCenterX = params.x + params.width * 0.5f + AppleMotion.projectMomentum(vx, 0.996f)
        val targetX = if (projectedCenterX < (bounds.left + bounds.right) * 0.5f) bounds.left else maxX
        val targetY = (params.y + AppleMotion.projectMomentum(vy, 0.996f)).roundToInt().coerceIn(bounds.top, maxY)

        val d0x = (params.x - targetX).toFloat()
        val d0y = (params.y - targetY).toFloat()
        if (abs(d0x) < 1f && abs(d0y) < 1f && abs(vx) < 20f && abs(vy) < 20f) {
            params.x = targetX
            params.y = targetY
            runCatching { windowManager.updateViewLayout(root, params) }
            return
        }

        // 临界阻尼弹簧（damping = 1.0, response = 0.38s），解析解无帧率误差、零过冲、精确继承手速。
        val omega = (2.0 * PI / 0.38).toFloat()
        val startNanos = System.nanoTime()
        cancelSpringMotion()
        val choreographer = Choreographer.getInstance()
        val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!attached || springFrameCallback !== this) return
                val t = ((frameTimeNanos - startNanos).coerceAtLeast(0L) / 1_000_000_000.0).toFloat()
                val decay = exp((-omega * t).toDouble()).toFloat()
                val dx = (d0x + (vx + omega * d0x) * t) * decay
                val dy = (d0y + (vy + omega * d0y) * t) * decay
                val curVx = (vx - omega * (vx + omega * d0x) * t) * decay
                val curVy = (vy - omega * (vy + omega * d0y) * t) * decay
                val settled = t >= 1.4f || (abs(dx) < 0.5f && abs(dy) < 0.5f && abs(curVx) < 8f && abs(curVy) < 8f)
                if (settled) {
                    params.x = targetX
                    params.y = targetY
                    springFrameCallback = null
                    runCatching { windowManager.updateViewLayout(root, params) }
                } else {
                    params.x = (targetX + dx).roundToInt()
                    params.y = (targetY + dy).roundToInt()
                    runCatching { windowManager.updateViewLayout(root, params) }
                    choreographer.postFrameCallback(this)
                }
            }
        }
        springFrameCallback = callback
        choreographer.postFrameCallback(callback)
    }

    private fun findNextPlayableEpisode(): Pair<String, Episode>? {
        val current = session.selection ?: return null
        val routes = repository.getPlaybackRoutes(current.movieId)
        val route = routes.firstOrNull { it.id == current.routeId } ?: routes.firstOrNull() ?: return null
        val idx = route.episodes.indexOfFirst { it.number == current.episode }
        val next = route.episodes.drop((idx + 1).coerceAtLeast(0))
            .firstOrNull { it.url.isNotBlank() && it.resolver == null } ?: return null
        return route.id to next
    }

    private fun advanceToNextEpisode(): Boolean {
        val current = session.selection ?: return false
        val (targetRouteId, next) = findNextPlayableEpisode() ?: return false
        session.saveProgress(repository)
        val movieDuration = repository.getMovie(current.movieId)?.durationMillis ?: 0L
        session.ensurePlayback(
            RetainedPlayback(
                movieId = current.movieId,
                routeId = targetRouteId,
                episode = next.number,
                url = next.url,
                headers = next.headers,
                originalEpisode = next,
                replay = current.replay,
                requestId = current.requestId,
            ),
            durationMillis = movieDuration,
            startMillis = Playback.Start,
            forcePlay = true,
        )
        titleView.text = listOf(title.substringBefore(" · "), next.name).filter { it.isNotBlank() }.joinToString(" · ")
        syncPlaybackState()
        return true
    }

    private fun updateResponsiveControls(widthPx: Int) {
        val widthDp = widthPx / density
        titleView.visibility = if (widthDp >= 198f) View.VISIBLE else View.INVISIBLE
        val showStepButtons = widthDp >= 216f
        muteButton.visibility = if (widthDp >= 212f) View.VISIBLE else View.GONE
        speedButton.visibility = if (widthDp >= 252f) View.VISIBLE else View.GONE
        rewindButton.visibility = if (showStepButtons) View.VISIBLE else View.GONE
        forwardButton.visibility = if (showStepButtons) View.VISIBLE else View.GONE
        nextButton.visibility = if (widthDp >= 256f && findNextPlayableEpisode() != null) View.VISIBLE else View.GONE
    }

    private fun showSizeBadge(widthPx: Int) {
        val bounds = screenBounds()
        val (_, maxW) = widthLimits(bounds)
        val pct = ((widthPx.toFloat() / maxW.coerceAtLeast(1)) * 100f).roundToInt().coerceIn(20, 100)
        sizeBadge.text = "$pct%"
        sizeBadge.visibility = View.VISIBLE
    }

    private fun setControlsVisible(visible: Boolean, animated: Boolean) {
        controlsVisible = visible
        handler.removeCallbacks(autoHideTask)
        controlsOverlay.animate().cancel()
        if (visible) {
            controlsOverlay.visibility = View.VISIBLE
            if (animated) {
                controlsOverlay.animate().alpha(1f).setDuration(160L).start()
            } else {
                controlsOverlay.alpha = 1f
            }
            scheduleAutoHide()
        } else {
            if (animated) {
                controlsOverlay.animate().alpha(0f).setDuration(180L).withEndAction {
                    if (!controlsVisible) controlsOverlay.visibility = View.GONE
                }.start()
            } else {
                controlsOverlay.alpha = 0f
                controlsOverlay.visibility = View.GONE
            }
        }
    }

    private fun scheduleAutoHide() {
        handler.removeCallbacks(autoHideTask)
        if (!attached || !controlsVisible || seekSlider.isDragging) return
        if (session.controller.playbackRequested) {
            handler.postDelayed(autoHideTask, FloatingWindowSpec.ControlsAutoHideMillis)
        }
    }

    private fun seekByDelta(deltaMillis: Long) {
        val controller = session.controller
        val duration = controller.getDuration()
        if (duration <= 0L) return
        val target = (controller.getPosition() + deltaMillis).coerceIn(0L, duration)
        controller.seek(target)
        session.saveProgress(repository)
        syncPlaybackState()
    }

    private fun syncPlaybackState() {
        if (!attached) return
        val controller = session.controller
        val isDocked = dockedSide != 0
        if (!isDocked) {
            val liveAspect = controller.videoAspectRatio?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0.55f, 2.35f)
            if (liveAspect != null && abs(liveAspect - videoAspect) > 0.04f) {
                videoAspect = liveAspect
                clampAndApplyLayout(params.width, (params.width / videoAspect).roundToInt(), params.x, params.y)
            }
        }
        val playing = controller.playbackRequested
        val buffering = controller.isBuffering
        val error = controller.errorMessage?.takeIf { it.isNotBlank() }
        // 贴边纯听剧态不强制亮屏，大幅省电。
        val shouldKeepAwake = !isDocked && (controller.isPlaying || buffering)
        if (shouldKeepAwake != keepingScreenOn) {
            keepingScreenOn = shouldKeepAwake
            if (shouldKeepAwake) params.flags = params.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            else params.flags = params.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON.inv()
            runCatching { windowManager.updateViewLayout(root, params) }
        }
        if (isDocked) {
            earTabView.setAudioState(playing = controller.isPlaying || buffering, muted = controller.isMuted)
        } else {
            muteButton.setIcon(
                pathData = if (controller.isMuted) Theme.IconPaths.VolumeMute else Theme.IconPaths.Volume,
                filled = false,
            )
            muteButton.contentDescription = if (controller.isMuted) "取消静音" else "静音"
            speedButton.setLabel(formatFloatingSpeedLabel(controller.speed))
            playButton.setIcon(
                pathData = if (playing) Theme.IconPaths.Pause else Theme.IconPaths.Play,
                filled = !playing,
                offsetXDp = if (playing) 0f else 1.2f,
            )
            playButton.visibility = if (buffering) View.INVISIBLE else View.VISIBLE
            bufferingSpinner.visibility = if (buffering) View.VISIBLE else View.GONE
            if (error != null) {
                errorTextView.text = error
                errorOverlay.visibility = View.VISIBLE
                centerRow.visibility = View.INVISIBLE
                if (!controlsVisible) setControlsVisible(true, animated = false)
            } else {
                errorOverlay.visibility = View.GONE
                centerRow.visibility = View.VISIBLE
                if (!playing && !controlsVisible) {
                    setControlsVisible(true, animated = true)
                }
            }
        }

        val duration = controller.getDuration().coerceAtLeast(0L)
        val position = controller.getPosition().coerceIn(0L, if (duration > 0L) duration else Long.MAX_VALUE)
        val buffered = controller.bufferedPosition.coerceIn(0L, if (duration > 0L) duration else Long.MAX_VALUE)
        if (!seekSlider.isDragging && !isDocked) {
            val fraction = if (duration > 0L) (position.toFloat() / duration.toFloat()).coerceIn(0f, 1f) else 0f
            val bufferedFraction = if (duration > 0L) (buffered.toFloat() / duration.toFloat()).coerceIn(0f, 1f) else 0f
            seekSlider.setProgress(fraction, bufferedFraction)
            timeView.text = "${formatTime(position)} / ${formatDurationOrPlaceholder(duration)}"
        }

        if (!isDocked) {
            val cue = controller.activeEmbeddedCueText?.trim().orEmpty()
            if (cue.isNotEmpty()) {
                if (subtitleView.text != cue) subtitleView.text = cue
                if (subtitleView.visibility != View.VISIBLE) subtitleView.visibility = View.VISIBLE
                val lp = subtitleView.layoutParams as? FrameLayout.LayoutParams
                val targetBottom = if (controlsVisible) dp(42f) else dp(8f)
                if (lp != null && lp.bottomMargin != targetBottom) {
                    lp.bottomMargin = targetBottom
                    subtitleView.layoutParams = lp
                }
            } else if (subtitleView.visibility != View.GONE) {
                subtitleView.visibility = View.GONE
            }
        }

        val currentKey = session.selection?.key
        if (controller.isCompleted) session.onBackgroundEnd(repository)
        if (controller.isCompleted && currentKey != null && lastAutoNextKey != currentKey &&
            PlaybackNetworkPreferences.readAutoPlayNext(context)
        ) {
            lastAutoNextKey = currentKey
            advanceToNextEpisode()
        }

        val now = SystemClock.elapsedRealtime()
        if (now - lastSavedAt >= FloatingWindowSpec.HistorySaveIntervalMillis) {
            lastSavedAt = now
            session.saveProgress(repository)
        }
    }
}

/** 带液态玻璃镜面边缘高光与配置变更自适应的圆角悬浮容器。 */
private class FloatingGlassFrame(
    context: Context,
    private val cornerRadiusPx: Float,
    private val onScreenConfigChanged: () -> Unit,
) : FrameLayout(context) {
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * context.resources.displayMetrics.density
    }
    private val borderRect = RectF()
    private var shaderWidth = 0
    private var shaderHeight = 0

    override fun onConfigurationChanged(newConfig: Configuration?) {
        super.onConfigurationChanged(newConfig)
        onScreenConfigChanged()
    }

    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        if (width <= 0 || height <= 0) return
        if (shaderWidth != width || shaderHeight != height) {
            shaderWidth = width
            shaderHeight = height
            borderPaint.shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                intArrayOf(0x6EFFFFFF, 0x22FFFFFF, 0x40000000),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        val inset = borderPaint.strokeWidth * 0.5f
        borderRect.set(inset, inset, width - inset, height - inset)
        canvas.drawRoundRect(borderRect, cornerRadiusPx - inset, cornerRadiusPx - inset, borderPaint)
    }
}

/** 悬浮小窗内液态玻璃圆形矢量图标按钮。 */
private class GlassCircleIconButton(
    context: Context,
    pathData: String,
    private var filled: Boolean,
    private val iconSizeDp: Float,
    strokeWidthDp: Float = 1f,
) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x7A222E40.toInt() }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokeWidthDp * density
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF7F9FF.toInt()
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var rawPath: Path = PathParser.createPathFromPathData(pathData) ?: Path()
    private val drawPath = Path()
    private val matrix = Matrix()
    private var currentPathData = pathData
    private var offsetXDp = 0f
    private var shaderWidth = 0
    private var shaderHeight = 0

    init {
        isClickable = true
        isFocusable = true
    }

    fun setIcon(pathData: String, filled: Boolean, offsetXDp: Float = 0f) {
        if (currentPathData == pathData && this.filled == filled && this.offsetXDp == offsetXDp) return
        currentPathData = pathData
        this.filled = filled
        this.offsetXDp = offsetXDp
        rawPath = PathParser.createPathFromPathData(pathData) ?: Path()
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                animate().scaleX(1.08f).scaleY(1.08f).setDuration(90L).start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val radius = minOf(width, height) * 0.5f - rimPaint.strokeWidth
        if (radius <= 0f) return
        if (shaderWidth != width || shaderHeight != height) {
            shaderWidth = width
            shaderHeight = height
            rimPaint.shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                intArrayOf(0x78FFFFFF, 0x20FFFFFF, 0x35000000),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx, cy, radius, fillPaint)
        canvas.drawCircle(cx, cy, radius, rimPaint)

        val iconPx = iconSizeDp * density
        val scale = iconPx / Theme.Size.IconGrid
        matrix.reset()
        matrix.postScale(scale, scale)
        matrix.postTranslate(cx - iconPx * 0.5f + offsetXDp * density, cy - iconPx * 0.5f)
        drawPath.reset()
        rawPath.transform(matrix, drawPath)
        if (filled) {
            iconPaint.style = Paint.Style.FILL
        } else {
            iconPaint.style = Paint.Style.STROKE
            iconPaint.strokeWidth = Theme.Size.Stroke * scale
        }
        canvas.drawPath(drawPath, iconPaint)
    }
}

/** 悬浮小窗内液态玻璃圆形文字按钮（如 -10 / +10 / 倍速）。 */
private class GlassCircleTextButton(
    context: Context,
    private var label: String,
) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x72222E40.toInt() }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFF5F7FB.toInt()
        textAlign = Paint.Align.CENTER
        textSize = 10.5f * density
        typeface = Typeface.DEFAULT_BOLD
    }
    private var shaderWidth = 0
    private var shaderHeight = 0

    init {
        isClickable = true
        isFocusable = true
    }

    fun setLabel(newLabel: String) {
        if (label == newLabel) return
        label = newLabel
        textPaint.textSize = (if (newLabel.length >= 4) 9.5f else 10.5f) * density
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                animate().scaleX(1.08f).scaleY(1.08f).setDuration(90L).start()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width * 0.5f
        val cy = height * 0.5f
        val radius = minOf(width, height) * 0.5f - rimPaint.strokeWidth
        if (radius <= 0f) return
        if (shaderWidth != width || shaderHeight != height) {
            shaderWidth = width
            shaderHeight = height
            rimPaint.shader = LinearGradient(
                0f, 0f, width.toFloat(), height.toFloat(),
                intArrayOf(0x6EFFFFFF, 0x20FFFFFF, 0x35000000),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx, cy, radius, fillPaint)
        canvas.drawCircle(cx, cy, radius, rimPaint)
        val baseline = cy - (textPaint.descent() + textPaint.ascent()) * 0.5f
        canvas.drawText(label, cx, baseline, textPaint)
    }
}

/** 悬浮小窗内轻量可拖动进度滑块：支持实时预览与防误触整窗拖动拦截。 */
private class FloatingSeekSlider(
    context: Context,
    accentColor: Int,
    private val onScrubStart: () -> Unit,
    private val onScrubMove: (Float) -> Unit,
    private val onScrubEnd: (Float) -> Unit,
) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x52FFFFFF }
    private val bufferedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x78C8D4E6 }
    private val progressPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF7F9FF.toInt() }
    private val thumbRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = 0x80FFFFFF.toInt()
    }
    private val rect = RectF()

    var isDragging: Boolean = false
        private set
    private var progress = 0f
    private var buffered = 0f

    fun setProgress(value: Float, bufferedValue: Float) {
        progress = value.coerceIn(0f, 1f)
        buffered = bufferedValue.coerceIn(0f, 1f)
        invalidate()
    }

    private fun fractionForX(x: Float): Float {
        val pad = 7f * density
        val usable = (width - pad * 2f).coerceAtLeast(1f)
        return ((x - pad) / usable).coerceIn(0f, 1f)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                isDragging = true
                progress = fractionForX(event.x)
                onScrubStart()
                onScrubMove(progress)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!isDragging) return false
                progress = fractionForX(event.x)
                onScrubMove(progress)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!isDragging) return false
                isDragging = false
                parent?.requestDisallowInterceptTouchEvent(false)
                progress = fractionForX(event.x)
                onScrubEnd(progress)
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val pad = 7f * density
        val trackHeight = (if (isDragging) 5f else 3.5f) * density
        val cy = height * 0.5f
        val left = pad
        val right = (width - pad).coerceAtLeast(left + 1f)
        val radius = trackHeight * 0.5f

        rect.set(left, cy - radius, right, cy + radius)
        canvas.drawRoundRect(rect, radius, radius, trackPaint)

        if (buffered > 0f) {
            rect.set(left, cy - radius, left + (right - left) * buffered, cy + radius)
            canvas.drawRoundRect(rect, radius, radius, bufferedPaint)
        }
        val thumbX = left + (right - left) * progress
        if (progress > 0f) {
            rect.set(left, cy - radius, thumbX, cy + radius)
            canvas.drawRoundRect(rect, radius, radius, progressPaint)
        }
        val thumbRadius = (if (isDragging) 7.5f else 5.5f) * density
        canvas.drawCircle(thumbX, cy, thumbRadius, thumbPaint)
        canvas.drawCircle(thumbX, cy, thumbRadius, thumbRimPaint)
    }
}

/** 悬浮小窗右下角弧形拖拽缩放角标。 */
private class ResizeGripView(context: Context) : View(context) {
    private val density = context.resources.displayMetrics.density
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = 2.2f * density
        color = 0xCCFFFFFF.toInt()
    }
    private val arcRect = RectF()

    init {
        contentDescription = "拖动调整小窗大小"
    }

    override fun onDraw(canvas: Canvas) {
        val margin = 7f * density
        val diameter = 14f * density
        val right = width - margin
        val bottom = height - margin
        arcRect.set(right - diameter, bottom - diameter, right, bottom)
        canvas.drawArc(arcRect, 8f, 74f, false, arcPaint)
    }
}

/** 贴边听剧“微耳标”视图：极简半透明深色玻璃把手 + 向内展开箭头 + 播放态呼吸声波点。 */
private class FloatingEarTabView(
    context: Context,
    private val accentColor: Int,
) : View(context) {
    private val density = context.resources.displayMetrics.density
    private var dockSide = 1 // -1=左边缘，+1=右边缘
    private var isPlayingAudio = true
    private var isMutedAudio = false

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xCC141B29.toInt()
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 2.2f * density
        color = 0xFFF5F7FB.toInt()
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val arrowPath = Path()

    fun setDockSide(side: Int) {
        if (dockSide == side) return
        dockSide = side
        invalidate()
    }

    fun setAudioState(playing: Boolean, muted: Boolean) {
        if (isPlayingAudio == playing && isMutedAudio == muted) return
        isPlayingAudio = playing
        isMutedAudio = muted
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // 顶部状态指示点：播音中亮主题强调色，静音或暂停为柔灰
        dotPaint.color = when {
            isMutedAudio -> 0x80FF7878.toInt()
            isPlayingAudio -> accentColor
            else -> 0x70FFFFFF
        }
        val cx = w * 0.5f
        canvas.drawCircle(cx, h * 0.30f, 3.6f * density, dotPaint)

        // 下方指向屏幕内侧的展开箭头
        val arrowY = h * 0.62f
        val halfW = 3.8f * density
        val halfH = 6.2f * density
        arrowPath.reset()
        if (dockSide < 0) {
            // 停靠左侧 -> 箭头指向右
            arrowPath.moveTo(cx - halfW * 0.6f, arrowY - halfH)
            arrowPath.lineTo(cx + halfW, arrowY)
            arrowPath.lineTo(cx - halfW * 0.6f, arrowY + halfH)
        } else {
            // 停靠右侧 -> 箭头指向左
            arrowPath.moveTo(cx + halfW * 0.6f, arrowY - halfH)
            arrowPath.lineTo(cx - halfW, arrowY)
            arrowPath.lineTo(cx + halfW * 0.6f, arrowY + halfH)
        }
        canvas.drawPath(arrowPath, arrowPaint)
    }
}
