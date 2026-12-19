/*
 * Copyright 2025 Kyant
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *     http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Modified 2026-11-02 for Moying: adapted Kyant0/AndroidLiquidGlass,
 * commit 65ab177e90e5c1d8c62e70cf7755841982da65f6.
 * Revised 2026-11-03: use the shared glass shader, uniform binder and GPU blur
 * with the existing video-only PixelCopy texture as node content.
 */
package com.moying.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import kotlin.math.ceil

/** 仅在视频平面提供像素，文字和按钮永远不进入折射输入。 */
val LocalVideoBackdrop = staticCompositionLocalOf<VideoBackdrop?> { null }

/** 当首帧尚未渲染、封面海报覆盖视频舞台时，供舞台浮层折射真实海报/影院底图的 GPU 采样层。 */
internal data class VideoStageFallbackBackdrop(
    val backdrop: AmbientBackdrop,
    val preferOverVideo: Boolean,
)

internal val LocalVideoStageFallbackBackdrop = staticCompositionLocalOf<VideoStageFallbackBackdrop?> { null }

internal interface VideoRefractionRenderer {
    /** 输入：既有视频帧、局部像素几何、触点和底色；输出：是否成功绘制导航同款材质。 */
    fun draw(
        canvas: Canvas,
        frame: VideoBackdropFrame?,
        glassBounds: Rect,
        size: Size,
        cornerRadii: FloatArray,
        tint: Color = Theme.Glass.RefractedTint,
        touch: Offset = Offset.Zero,
        press: Float = 0f,
        releaseProgress: Float = 0f,
        tuning: GlassTuning = GlassTuning.Default,
        lightDirection: Offset = Offset(Theme.NavGlass.LightX, Theme.NavGlass.LightY),
        externalHighlight: Boolean = false,
    ): Boolean

    /** 输入：无；输出：释放显示列表及旧帧引用，不回收 PixelCopy 仍可能使用的位图。 */
    fun dispose()
}

internal fun createVideoRefractionRenderer(density: Float, style: CatalogGlassStyle = CatalogGlassStyle.DEFAULT): VideoRefractionRenderer? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching { Api33VideoRefractionRenderer(density, style) }.getOrNull()
    } else null

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class Api33VideoRefractionRenderer(private val density: Float, private val style: CatalogGlassStyle) : VideoRefractionRenderer {
    private val shader = SharedNavigationGlassProgram.shader
    private var blur: RenderEffect? = null
    private var previousBlurRadius = Float.NaN
    private val node = RenderNode("MoyingVideoGlass").apply { setClipToBounds(true) }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val destination = RectF()
    private var recordedScale = 1f
    private var previousScale = 1f
    private var boundBitmap: Bitmap? = null
    private var boundVersion = Long.MIN_VALUE
    private var recordedSize = Size.Unspecified
    private var recordedGlassBounds = Rect.Zero
    private var recordedVideoBounds = Rect.Zero
    private var previousSize = Size.Unspecified
    private var previousTouch = Offset.Unspecified
    private var previousPress = Float.NaN
    private var previousRelease = Float.NaN
    private var previousRadii: FloatArray? = null
    private var previousTint: Color? = null
    private var previousTuning = GlassTuning.Default
    private var previousLight = Offset.Unspecified
    private var previousDark: Boolean? = null
    private var previousExternalHighlight: Boolean? = null
    private var disposed = false

    override fun draw(
        canvas: Canvas,
        frame: VideoBackdropFrame?,
        glassBounds: Rect,
        size: Size,
        cornerRadii: FloatArray,
        tint: Color,
        touch: Offset,
        press: Float,
        releaseProgress: Float,
        tuning: GlassTuning,
        lightDirection: Offset,
        externalHighlight: Boolean,
    ): Boolean {
        if (disposed || !canvas.isHardwareAccelerated || size.width <= 0f || size.height <= 0f ||
            glassBounds.width <= 0f || glassBounds.height <= 0f
        ) return false
        val activeFrame = frame?.takeIf { !it.bitmap.isRecycled && it.videoBounds.width > 0f && it.videoBounds.height > 0f }
            ?: return false
        val scale = if (style == CatalogGlassStyle.SCROLL) {
            videoGlassRenderScale(size.width, size.height, density, tuning.blur)
        } else 1f
        val layerSize = size * scale
        val layerDensity = density * scale
        val padding = ceil(Theme.NavGlass.SamplePadding.value * layerDensity)
        val bitmap = activeFrame.bitmap
        val frameVersion = activeFrame.version
        val videoBounds = activeFrame.videoBounds
        return try {
            if (boundBitmap !== bitmap || boundVersion != frameVersion || recordedSize != size || recordedScale != scale ||
                recordedGlassBounds != glassBounds || recordedVideoBounds != videoBounds
            ) {
                val width = ceil(layerSize.width + padding * 2f).toInt()
                val height = ceil(layerSize.height + padding * 2f).toInt()
                node.setPosition(0, 0, width, height)
                val recording = node.beginRecording(width, height)
                try {
                    recording.drawColor(AndroidColor.BLACK)
                    // 输入视频 root 坐标；输出带采样边距的局部背景，位于视频旁黑边的按钮也可折射邻近视频边缘并保留完整玻璃光影。
                    val scaleX = (glassBounds.width / layerSize.width).coerceAtLeast(.01f)
                    val scaleY = (glassBounds.height / layerSize.height).coerceAtLeast(.01f)
                    destination.set(
                        padding + (videoBounds.left - glassBounds.left) / scaleX,
                        padding + (videoBounds.top - glassBounds.top) / scaleY,
                        padding + (videoBounds.right - glassBounds.left) / scaleX,
                        padding + (videoBounds.bottom - glassBounds.top) / scaleY,
                    )
                    if (destination.right > 0f && destination.bottom > 0f &&
                        destination.left < width.toFloat() && destination.top < height.toFloat()
                    ) {
                        recording.drawBitmap(bitmap, null, destination, bitmapPaint)
                    }
                } finally { node.endRecording() }
                boundBitmap = bitmap
                boundVersion = frameVersion
                recordedScale = scale
                recordedSize = size
                recordedGlassBounds = glassBounds
                recordedVideoBounds = videoBounds
            }
            val currentDark = Theme.isDark
            if (previousSize != size || previousScale != scale || previousTouch != touch || previousPress != press || previousRelease != releaseProgress || previousTint != tint ||
                previousRadii?.contentEquals(cornerRadii) != true || previousTuning != tuning || previousLight != lightDirection ||
                previousDark != currentDark || previousExternalHighlight != externalHighlight
            ) {
                // 同一 binder、Shader 和模糊链；播放器没有导航选择胶囊，其余光学参数完全复用。
                val radii = if (scale == 1f) cornerRadii else FloatArray(cornerRadii.size) { cornerRadii[it] * scale }
                bindNavigationGlassUniforms(shader, layerDensity, layerSize, padding, Rect.Zero, touch * scale, press,
                    radii, selectionLens = false, surfaceTint = tint, releaseProgress = releaseProgress, style = style,
                    tuning = tuning, lightDirection = lightDirection, externalHighlight = externalHighlight)
                val blurRadius = catalogBlurRadius(style, press, tuning) * layerDensity
                if (blurRadius != previousBlurRadius) {
                    blur = createNavigationGlassBlur(layerDensity, style, press, tuning)
                    previousBlurRadius = blurRadius
                }
                node.setRenderEffect(snapshotNavigationGlassFilter(shader, blur))
                previousScale = scale
                previousSize = size
                previousTouch = touch
                previousPress = press
                previousRelease = releaseProgress
                previousTint = tint
                previousTuning = tuning
                previousLight = lightDirection
                previousDark = currentDark
                previousExternalHighlight = externalHighlight
                previousRadii = cornerRadii.copyOf()
            }
            val checkpoint = canvas.save()
            try {
                // 仅将折射层映射回原尺寸。前景文字和手势坐标始终使用原始像素。
                if (scale != 1f) canvas.scale(1f / scale, 1f / scale)
                canvas.translate(-padding, -padding)
                canvas.drawRenderNode(node)
            } finally { canvas.restoreToCount(checkpoint) }
            true
        } catch (_: IllegalArgumentException) {
            dispose()
            false
        } catch (_: IllegalStateException) {
            dispose()
            false
        }
    }

    override fun dispose() {
        if (disposed) return
        disposed = true
        node.setRenderEffect(null)
        node.discardDisplayList()
        boundBitmap = null
        blur = null
        previousRadii = null
    }
}
