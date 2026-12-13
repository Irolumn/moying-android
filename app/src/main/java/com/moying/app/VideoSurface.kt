package com.moying.app

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** 轻量帧抓取器：利用系统 PixelCopy 从当前正在播放的 SurfaceView 直接抓取缩略图（精彩片段书签共用）。 */
@Stable
class VideoFrameCapturer {
    @Volatile private var activeView: SurfaceView? = null

    internal fun bind(view: SurfaceView?) {
        activeView = view
    }

    suspend fun captureFrame(maxWidth: Int = 320, maxHeight: Int = 180): Bitmap? {
        val view = activeView ?: return null
        val surface = view.holder.surface ?: return null
        if (!surface.isValid || view.width <= 0 || view.height <= 0) return null
        val scale = minOf(maxWidth.toFloat() / view.width, maxHeight.toFloat() / view.height, 1f)
        val outW = (view.width * scale).toInt().coerceIn(32, maxWidth)
        val outH = (view.height * scale).toInt().coerceIn(18, maxHeight)
        val bitmap = runCatching { Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return null
        return suspendCancellableCoroutine { cont ->
            try {
                PixelCopy.request(
                    view,
                    bitmap,
                    { result ->
                        if (result == PixelCopy.SUCCESS) {
                            cont.resume(bitmap)
                        } else {
                            bitmap.recycle()
                            cont.resume(null)
                        }
                    },
                    Handler(Looper.getMainLooper()),
                )
            } catch (_: Exception) {
                bitmap.recycle()
                if (cont.isActive) cont.resume(null)
            }
        }
    }
}

/**
 * 把真实的 SurfaceView 塞进 Compose。
 * 画布准备好后回调 controller.attachSurface()，播放器才知道往哪儿画。
 */
@Composable
fun VideoSurface(
    controller: PlayerController,
    modifier: Modifier = Modifier,
    backdrop: VideoBackdrop? = null,
    capturer: VideoFrameCapturer? = null,
) {
    val binding = remember { VideoSurfaceBinding() }
    DisposableEffect(binding) { onDispose { binding.release() } }
    AndroidView(
        modifier = modifier.onGloballyPositioned { binding.updateBounds(it.boundsInRoot()) },
        factory = { context ->
            SurfaceView(context).also { binding.bind(it, controller, backdrop, capturer) }
        },
        update = { binding.bind(it, controller, backdrop, capturer) },
    )
}

/** 为当前 AndroidView 保存唯一 Holder 监听；参数变化时正确解绑旧 controller / backdrop。 */
private class VideoSurfaceBinding {
    private var view: SurfaceView? = null
    private var controller: PlayerController? = null
    private var backdrop: VideoBackdrop? = null
    private var capturer: VideoFrameCapturer? = null
    private var surfaceReady = false
    private var attachedSurface: android.view.Surface? = null
    private var bounds = Rect.Zero
    private fun attachIfValid(holder: SurfaceHolder) {
        val surface = holder.surface
        if (surface == null || !surface.isValid) return
        surfaceReady = true
        if (attachedSurface === surface) return
        attachedSurface = surface
        controller?.attachSurface(holder)
    }
    private val callback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            if (view?.holder !== holder) return
            attachIfValid(holder)
        }

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            if (view?.holder !== holder) return
            if (width > 0 && height > 0) attachIfValid(holder)
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            if (view?.holder !== holder) return
            surfaceReady = false
            attachedSurface = null
            controller?.detachSurface(holder)
        }
    }
    private val attachment = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(attached: View) {
            val source = view ?: return
            attachIfValid(source.holder)
        }
        override fun onViewDetachedFromWindow(detached: View) {
            view?.holder?.let { controller?.detachSurface(it) }
            surfaceReady = false
            attachedSurface = null
        }
    }

    /** 输入：原生视图和最新参数；输出：绑定实际播放器，并把可选背景采样接到同一视图。 */
    fun bind(source: SurfaceView, nextController: PlayerController, nextBackdrop: VideoBackdrop?, nextCapturer: VideoFrameCapturer?) {
        if (view !== source) {
            release()
            view = source
            surfaceReady = source.holder.surface?.isValid == true
            source.holder.addCallback(callback)
            source.addOnAttachStateChangeListener(attachment)
        }
        if (capturer !== nextCapturer) {
            capturer?.bind(null)
            capturer = nextCapturer
        }
        nextCapturer?.bind(source)
        if (controller !== nextController) {
            if (surfaceReady) controller?.detachSurface(source.holder)
            controller = nextController
            attachedSurface = null
            if (surfaceReady) attachIfValid(source.holder)
        }
        if (backdrop !== nextBackdrop) {
            backdrop?.detach(source)
            backdrop = nextBackdrop
            nextBackdrop?.attach(source)
            if (bounds != Rect.Zero) nextBackdrop?.updateBounds(source, bounds)
        }
    }

    /** 输入：Compose 根坐标；输出：向采样器同步视频画面位置和尺寸。 */
    fun updateBounds(value: Rect) {
        bounds = value
        view?.let { backdrop?.updateBounds(it, value) }
    }

    fun release() {
        capturer?.bind(null)
        view?.let { old ->
            old.holder.removeCallback(callback)
            old.removeOnAttachStateChangeListener(attachment)
            backdrop?.detach(old)
            controller?.detachSurface(old.holder)
        }
        view = null
        controller = null
        backdrop = null
        capturer = null
        surfaceReady = false
        attachedSurface = null
        bounds = Rect.Zero
    }
}
