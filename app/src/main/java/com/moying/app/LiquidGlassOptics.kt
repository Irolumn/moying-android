/*
 * Copyright 2025 Kyant
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *     http://www.apache.org/licenses/LICENSE-2.0
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND.
 * Full license: assets/licenses/Kyant-Backdrop-Apache-2.0.txt.
 *
 * Adapted 2026-12-11 for Moying from Kyant0/AndroidLiquidGlass (kmp):
 * - backdrop/src/commonMain/kotlin/com/kyant/backdrop/shadow/Shadow.kt & ShadowModifier.kt
 * - backdrop/src/commonMain/kotlin/com/kyant/backdrop/shadow/InnerShadow.kt & InnerShadowModifier.kt
 * - backdrop/src/commonMain/kotlin/com/kyant/backdrop/highlight/Highlight.kt, HighlightStyle.kt & HighlightModifier.kt
 * - app/src/commonMain/kotlin/com/kyant/backdrop/catalog/utils/InteractiveHighlight.kt
 * Added Offscreen layer caching, symmetric negative-offset bounds, and
 * continuous 2D tilt light-vector support to eliminate flat-angle highlight jumps.
 */
package com.moying.app

import android.graphics.BlurMaskFilter
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.PaintingStyle
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ceil

/** 流畅性能模式开关：中低 RAM 设备默认开启，也可在设置中手动切换，减少离屏图层与单卡背景采样开销。 */
internal val LocalGlassPerformanceMode = staticCompositionLocalOf { false }

/** 倾斜高光向量量化死区：过滤陀螺仪微抖，避免静止或微晃时 120Hz 反复重录 HighlightLayer。 */
internal const val HighlightLightQuantizeEpsilon = 0.006f

internal fun highlightLightChanged(previous: Offset, current: Offset): Boolean =
    abs(previous.x - current.x) > HighlightLightQuantizeEpsilon ||
        abs(previous.y - current.y) > HighlightLightQuantizeEpsilon

/** 中空外投影几何布局（供单元测试与 ShadowNode 共用）。 */
internal data class HollowShadowLayout(
    val padX: Float,
    val padY: Float,
    val layerWidth: Int,
    val layerHeight: Int,
)

internal fun computeHollowShadowLayout(
    width: Float,
    height: Float,
    radiusPx: Float,
    offsetX: Float,
    offsetY: Float,
): HollowShadowLayout {
    val safeRadius = radiusPx.coerceAtLeast(0f)
    val padX = safeRadius * 2f + abs(offsetX)
    val padY = safeRadius * 2f + abs(offsetY)
    val layerW = ceil(width.coerceAtLeast(0f) + padX * 2f).toInt().coerceAtLeast(1)
    val layerH = ceil(height.coerceAtLeast(0f) + padY * 2f).toInt().coerceAtLeast(1)
    return HollowShadowLayout(padX = padX, padY = padY, layerWidth = layerW, layerHeight = layerH)
}

/** 复刻 Kyant0 Shadow：Offscreen 镂空中心的外投影，让透明液态玻璃在亮/暗纯色底上轮廓分明且内部永不发灰。 */
@Immutable
data class LiquidGlassShadow(
    val radius: Dp = 18.dp,
    val offset: DpOffset = DpOffset(0.dp, 3.dp),
    val color: Color = Color.Black.copy(alpha = 0.12f),
    val alpha: Float = 1f,
    val blendMode: BlendMode = DrawScope.DefaultBlendMode,
)

/** 复刻 Kyant0 InnerShadow：玻璃内壁的柔焦凹陷/厚棱阴影，强化物理玻璃体量与按压通透感。 */
@Immutable
data class LiquidGlassInnerShadow(
    val radius: Dp = 8.dp,
    val offset: DpOffset = DpOffset(0.dp, 2.dp),
    val color: Color = Color.Black.copy(alpha = 0.10f),
    val alpha: Float = 1f,
    val blendMode: BlendMode = DrawScope.DefaultBlendMode,
)

enum class LiquidGlassHighlightMode {
    /** 迎光叠加柔光（BlendMode.Plus），适合深色背景与视频浮层，绝不画死白硬框。 */
    DEFAULT_PLUS,
    /** 明暗双瓣环境柔棱（亮瓣微光 + 暗瓣冷影），让浅色纯底上的液态玻璃轮廓自然立起。 */
    AMBIENT,
}

/** 复刻 Kyant0 Highlight：BlurMaskFilter 柔化 + 裁剪在轮廓内的定向玻璃边光。 */
@Immutable
data class LiquidGlassHighlight(
    val width: Dp = 0.65.dp,
    val blurRadius: Dp = 0.35.dp,
    val alpha: Float = 1f,
    val mode: LiquidGlassHighlightMode = LiquidGlassHighlightMode.DEFAULT_PLUS,
    val color: Color = Color.White.copy(alpha = 0.36f),
    val falloff: Float = 1.80f,
    val darkWeight: Float = 0.68f,
    val lightDirection: Offset = Offset(Theme.NavGlass.LightX, Theme.NavGlass.LightY),
) {
    val blendMode: BlendMode
        get() = if (mode == LiquidGlassHighlightMode.DEFAULT_PLUS) BlendMode.Plus else DrawScope.DefaultBlendMode
}

/** 按材质预设与深浅模式生成 Kyant0 风格默认中空外投影；流畅模式下收缩模糊半径并省去嵌套小胶囊外影以降低离屏带宽。 */
internal fun defaultLiquidGlassShadow(
    style: CatalogGlassStyle,
    isDark: Boolean,
    lowPower: Boolean = false,
): LiquidGlassShadow? = when (style) {
    CatalogGlassStyle.OSHIN_POSTER, CatalogGlassStyle.SLIDER_TRACK, CatalogGlassStyle.PLAYGROUND -> null
    CatalogGlassStyle.SLIDER_THUMB -> if (lowPower) null else LiquidGlassShadow(
        radius = 4.dp,
        offset = DpOffset(0.dp, 1.5.dp),
        color = Color.Black.copy(alpha = if (isDark) 0.24f else 0.10f),
    )
    CatalogGlassStyle.OSHIN_CONTROL -> LiquidGlassShadow(
        radius = if (lowPower) 6.dp else 11.dp,
        offset = DpOffset(0.dp, if (lowPower) 1.5.dp else 2.5.dp),
        color = Color.Black.copy(alpha = if (isDark) 0.30f else 0.14f),
    )
    CatalogGlassStyle.SCROLL -> LiquidGlassShadow(
        radius = if (lowPower) 9.dp else 16.dp,
        offset = DpOffset(0.dp, if (lowPower) 2.dp else 3.dp),
        color = Color.Black.copy(alpha = if (isDark) 0.28f else 0.12f),
    )
    CatalogGlassStyle.BOTTOM_TABS -> LiquidGlassShadow(
        radius = if (lowPower) 12.dp else 22.dp,
        offset = DpOffset(0.dp, if (lowPower) 2.5.dp else 4.dp),
        color = Color.Black.copy(alpha = if (isDark) 0.38f else 0.15f),
    )
    CatalogGlassStyle.OSHIN_PANEL -> LiquidGlassShadow(
        radius = if (lowPower) 14.dp else 26.dp,
        offset = DpOffset(0.dp, if (lowPower) 3.dp else 5.dp),
        color = Color.Black.copy(alpha = if (isDark) 0.42f else 0.16f),
    )
    CatalogGlassStyle.DEFAULT -> LiquidGlassShadow(
        radius = if (lowPower) 8.dp else 14.dp,
        offset = DpOffset(0.dp, if (lowPower) 2.dp else 2.5.dp),
        color = Color.Black.copy(alpha = if (isDark) 0.24f else 0.11f),
    )
}

/** 浅色模式下为小型液态按钮和胶囊补上克制的内壁厚度阴影；流畅模式跳过以省去每张卡片一层 Offscreen BlurEffect。 */
internal fun defaultLiquidGlassInnerShadow(
    style: CatalogGlassStyle,
    isDark: Boolean,
    lowPower: Boolean = false,
): LiquidGlassInnerShadow? = when {
    isDark || lowPower -> null
    style == CatalogGlassStyle.OSHIN_CONTROL -> LiquidGlassInnerShadow(
        radius = 6.dp,
        offset = DpOffset(0.dp, 2.dp),
        color = Color.Black.copy(alpha = 0.10f),
    )
    style == CatalogGlassStyle.SCROLL -> LiquidGlassInnerShadow(
        radius = 8.dp,
        offset = DpOffset(0.dp, 2.dp),
        color = Color.Black.copy(alpha = 0.08f),
    )
    style == CatalogGlassStyle.OSHIN_PANEL -> LiquidGlassInnerShadow(
        radius = 11.dp,
        offset = DpOffset(0.dp, 3.dp),
        color = Color.Black.copy(alpha = 0.09f),
    )
    else -> null
}

/** 按材质预设、深浅模式与用户高光滑块生成 Kyant0 柔化定向高光；流畅模式返回 null 并回退至单 Pass 着色器内高光。 */
internal fun defaultLiquidGlassHighlight(
    style: CatalogGlassStyle,
    isDark: Boolean,
    tuning: GlassTuning,
    lightDirection: Offset,
    lowPower: Boolean = false,
): LiquidGlassHighlight? {
    if (lowPower || style == CatalogGlassStyle.OSHIN_POSTER || style == CatalogGlassStyle.SLIDER_TRACK || style == CatalogGlassStyle.PLAYGROUND) {
        return null
    }
    val highlightScale = if (style.isTunable) (tuning.highlight * 2f).coerceIn(0f, 1.6f) else 1f
    if (highlightScale <= 0.01f) return null
    return if (isDark) {
        val baseAlpha = when (style) {
            CatalogGlassStyle.OSHIN_PANEL -> 0.34f
            CatalogGlassStyle.OSHIN_CONTROL -> 0.42f
            CatalogGlassStyle.SCROLL, CatalogGlassStyle.BOTTOM_TABS -> 0.38f
            CatalogGlassStyle.SLIDER_THUMB -> 0.38f
            else -> 0.32f
        }
        LiquidGlassHighlight(
            width = 0.80.dp,
            blurRadius = 0.35.dp,
            alpha = (baseAlpha * highlightScale).coerceIn(0f, 0.78f),
            mode = LiquidGlassHighlightMode.DEFAULT_PLUS,
            color = Color.White,
            falloff = 1.80f,
            lightDirection = lightDirection,
        )
    } else {
        val baseAlpha = when (style) {
            CatalogGlassStyle.OSHIN_PANEL -> 0.40f
            CatalogGlassStyle.OSHIN_CONTROL -> 0.48f
            CatalogGlassStyle.SCROLL, CatalogGlassStyle.BOTTOM_TABS -> 0.44f
            CatalogGlassStyle.SLIDER_THUMB -> 0.40f
            else -> 0.38f
        }
        LiquidGlassHighlight(
            width = 0.85.dp,
            blurRadius = 0.38.dp,
            alpha = (baseAlpha * highlightScale).coerceIn(0f, 0.82f),
            mode = LiquidGlassHighlightMode.AMBIENT,
            color = Color.White,
            falloff = 1.60f,
            darkWeight = 0.78f,
            lightDirection = lightDirection,
        )
    }
}

private val ClearMaskPaint by lazy(LazyThreadSafetyMode.NONE) {
    Paint().apply {
        blendMode = BlendMode.Clear
    }
}

private fun Canvas.clipOutlineCompat(outline: Outline, clipPath: Path?) {
    when (outline) {
        is Outline.Rectangle -> clipRect(outline.rect)
        is Outline.Rounded -> {
            val path = clipPath ?: Path()
            path.rewind()
            path.addRoundRect(outline.roundRect)
            clipPath(path)
        }
        is Outline.Generic -> clipPath(outline.path)
    }
}

private fun extractCornerRadii(outline: Outline, size: Size): FloatArray {
    val maxR = size.minDimension * 0.5f
    return if (outline is Outline.Rounded) {
        floatArrayOf(
            outline.roundRect.topLeftCornerRadius.x.coerceAtMost(maxR),
            outline.roundRect.topRightCornerRadius.x.coerceAtMost(maxR),
            outline.roundRect.bottomRightCornerRadius.x.coerceAtMost(maxR),
            outline.roundRect.bottomLeftCornerRadius.x.coerceAtMost(maxR),
        )
    } else {
        floatArrayOf(0f, 0f, 0f, 0f)
    }
}

// region Hollow Outer Shadow Modifier (Kyant0 ShadowModifier)

@Stable
internal fun Modifier.liquidGlassShadow(
    shape: () -> Shape,
    shadow: () -> LiquidGlassShadow?,
): Modifier = this then LiquidGlassShadowElement(shape, shadow)

private class LiquidGlassShadowElement(
    val shape: () -> Shape,
    val shadow: () -> LiquidGlassShadow?,
) : ModifierNodeElement<LiquidGlassShadowNode>() {
    override fun create(): LiquidGlassShadowNode = LiquidGlassShadowNode(shape, shadow)

    override fun update(node: LiquidGlassShadowNode) {
        node.shape = shape
        node.shadow = shadow
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "liquidGlassShadow"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LiquidGlassShadowElement) return false
        return shape == other.shape && shadow == other.shadow
    }

    override fun hashCode(): Int = 31 * shape.hashCode() + shadow.hashCode()
}

private class LiquidGlassShadowNode(
    var shape: () -> Shape,
    var shadow: () -> LiquidGlassShadow?,
) : DrawModifierNode, Modifier.Node() {
    override val shouldAutoInvalidate: Boolean = false

    private var shadowLayer: GraphicsLayer? = null
    private val paint = Paint().apply { isAntiAlias = true }
    private var lastSize = Size.Unspecified
    private var lastOutline: Outline? = null
    private var lastRadiusPx = Float.NaN
    private var lastOffsetX = Float.NaN
    private var lastOffsetY = Float.NaN
    private var lastColorArgb = 0
    private var lastLayout = HollowShadowLayout(0f, 0f, 1, 1)

    private fun ensureLayer(): GraphicsLayer = shadowLayer ?: requireGraphicsContext().createGraphicsLayer().apply {
        compositingStrategy = CompositingStrategy.Offscreen
    }.also { shadowLayer = it }

    override fun ContentDrawScope.draw() {
        val current = shadow()
        if (current != null && current.alpha > 0.001f && size.width > 0f && size.height > 0f) {
            val radiusPx = current.radius.toPx()
            if (radiusPx > 0.01f) {
                val layer = ensureLayer()
                val offsetX = current.offset.x.toPx()
                val offsetY = current.offset.y.toPx()
                val outline = shape().createOutline(size, layoutDirection, this)
                val colorArgb = current.color.toArgb()
                val dirty = size != lastSize ||
                    outline != lastOutline ||
                    radiusPx != lastRadiusPx ||
                    offsetX != lastOffsetX ||
                    offsetY != lastOffsetY ||
                    colorArgb != lastColorArgb
                if (dirty) {
                    val layout = computeHollowShadowLayout(size.width, size.height, radiusPx, offsetX, offsetY)
                    paint.color = current.color
                    paint.asFrameworkPaint().maskFilter = BlurMaskFilter(radiusPx, BlurMaskFilter.Blur.NORMAL)
                    layer.record(IntSize(layout.layerWidth, layout.layerHeight)) {
                        translate(layout.padX + offsetX, layout.padY + offsetY) {
                            val canvas = drawContext.canvas
                            canvas.drawOutline(outline, paint)
                            canvas.translate(-offsetX, -offsetY)
                            canvas.drawOutline(outline, ClearMaskPaint)
                            canvas.translate(offsetX, offsetY)
                        }
                    }
                    lastSize = size
                    lastOutline = outline
                    lastRadiusPx = radiusPx
                    lastOffsetX = offsetX
                    lastOffsetY = offsetY
                    lastColorArgb = colorArgb
                    lastLayout = layout
                }
                layer.alpha = current.alpha.coerceIn(0f, 1f)
                layer.blendMode = current.blendMode
                translate(-lastLayout.padX, -lastLayout.padY) {
                    drawLayer(layer)
                }
            }
        }
        drawContent()
    }

    override fun onDetach() {
        shadowLayer?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        shadowLayer = null
        lastOutline = null
        lastSize = Size.Unspecified
    }
}

// endregion

// region Dynamic Inner Shadow Modifier (Kyant0 InnerShadowModifier)

@Stable
internal fun Modifier.liquidGlassInnerShadow(
    shape: () -> Shape,
    shadow: () -> LiquidGlassInnerShadow?,
): Modifier = this then LiquidGlassInnerShadowElement(shape, shadow)

private class LiquidGlassInnerShadowElement(
    val shape: () -> Shape,
    val shadow: () -> LiquidGlassInnerShadow?,
) : ModifierNodeElement<LiquidGlassInnerShadowNode>() {
    override fun create(): LiquidGlassInnerShadowNode = LiquidGlassInnerShadowNode(shape, shadow)

    override fun update(node: LiquidGlassInnerShadowNode) {
        node.shape = shape
        node.shadow = shadow
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "liquidGlassInnerShadow"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LiquidGlassInnerShadowElement) return false
        return shape == other.shape && shadow == other.shadow
    }

    override fun hashCode(): Int = 31 * shape.hashCode() + shadow.hashCode()
}

private class LiquidGlassInnerShadowNode(
    var shape: () -> Shape,
    var shadow: () -> LiquidGlassInnerShadow?,
) : DrawModifierNode, Modifier.Node() {
    override val shouldAutoInvalidate: Boolean = false

    private var shadowLayer: GraphicsLayer? = null
    private var shadowEdgeShader: Any? = null
    private val paint = Paint().apply { isAntiAlias = true }
    private var clipPath: Path? = null
    private var lastSize = Size.Unspecified
    private var lastOutline: Outline? = null
    private var lastRadiusPx = Float.NaN
    private var lastOffsetX = Float.NaN
    private var lastOffsetY = Float.NaN
    private var lastColorArgb = 0

    private fun ensureLayer(): GraphicsLayer = shadowLayer ?: requireGraphicsContext().createGraphicsLayer().apply {
        compositingStrategy = CompositingStrategy.Offscreen
    }.also { shadowLayer = it }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val current = shadow() ?: return
        if (current.alpha <= 0.001f || size.width <= 0f || size.height <= 0f) return
        val radiusPx = current.radius.toPx()
        if (radiusPx <= 0.01f) return
        val offsetX = current.offset.x.toPx()
        val offsetY = current.offset.y.toPx()
        val outline = shape().createOutline(size, layoutDirection, this)

        // API 33+ 接入 ColorOS 17 ShadowEdge 单 Pass G2 防色带内阴影：零 Offscreen GraphicsLayer 分配，零 BlurEffect 显存带宽。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && outline !is Outline.Generic) {
            val shader = (shadowEdgeShader as? RuntimeShader)
                ?: runCatching { RuntimeShader(COLOROS_SHADOW_EDGE_INNER_SHADER) }.getOrNull().also { shadowEdgeShader = it }
            if (shader != null) {
                val radii = extractCornerRadii(outline, size)
                val fadeInPx = (radiusPx * 1.45f).coerceAtLeast(2f)
                val fadeOutPx = (radiusPx * 0.55f).coerceAtLeast(1.5f)
                val effectiveAlpha = (current.color.alpha * current.alpha).coerceIn(0f, 1f)
                shader.setFloatUniform("u_size", size.width, size.height)
                shader.setFloatUniform("u_cornerRadii", radii)
                shader.setFloatUniform(
                    "u_shadowColorAndAlpha",
                    current.color.red,
                    current.color.green,
                    current.color.blue,
                    effectiveAlpha,
                )
                shader.setFloatUniform("u_fadeParams", fadeInPx, fadeOutPx, offsetX, offsetY)
                shader.setFloatUniform("u_curveParams", 1.65f, 0.72f, 0.28f, 0.85f)
                drawOutline(outline, ShaderBrush(shader), blendMode = current.blendMode)
                return
            }
        }

        val layer = ensureLayer()
        val path = if (outline is Outline.Rounded) {
            clipPath ?: Path().also { clipPath = it }
        } else null
        val colorArgb = current.color.toArgb()
        val dirty = size != lastSize ||
            outline != lastOutline ||
            radiusPx != lastRadiusPx ||
            offsetX != lastOffsetX ||
            offsetY != lastOffsetY ||
            colorArgb != lastColorArgb
        if (dirty) {
            paint.color = current.color
            if (radiusPx != lastRadiusPx) {
                layer.renderEffect = BlurEffect(radiusPx, radiusPx, TileMode.Decal)
            }
            val layerSize = IntSize(ceil(size.width).toInt().coerceAtLeast(1), ceil(size.height).toInt().coerceAtLeast(1))
            layer.record(layerSize) {
                val canvas = drawContext.canvas
                canvas.save()
                canvas.clipOutlineCompat(outline, path)
                canvas.drawOutline(outline, paint)
                canvas.translate(offsetX, offsetY)
                canvas.drawOutline(outline, ClearMaskPaint)
                canvas.translate(-offsetX, -offsetY)
                canvas.restore()
            }
            lastSize = size
            lastOutline = outline
            lastRadiusPx = radiusPx
            lastOffsetX = offsetX
            lastOffsetY = offsetY
            lastColorArgb = colorArgb
        }
        layer.alpha = current.alpha.coerceIn(0f, 1f)
        layer.blendMode = current.blendMode
        val canvas = drawContext.canvas
        canvas.save()
        canvas.clipOutlineCompat(outline, path)
        drawLayer(layer)
        canvas.restore()
    }

    override fun onDetach() {
        shadowLayer?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        shadowLayer = null
        shadowEdgeShader = null
        clipPath = null
        lastOutline = null
        lastSize = Size.Unspecified
    }
}

// endregion

// region Blurred Directional Highlight Modifier (Kyant0 HighlightModifier)

@Stable
internal fun Modifier.liquidGlassHighlight(
    shape: () -> Shape,
    highlight: () -> LiquidGlassHighlight?,
): Modifier = this then LiquidGlassHighlightElement(shape, highlight)

private class LiquidGlassHighlightElement(
    val shape: () -> Shape,
    val highlight: () -> LiquidGlassHighlight?,
) : ModifierNodeElement<LiquidGlassHighlightNode>() {
    override fun create(): LiquidGlassHighlightNode = LiquidGlassHighlightNode(shape, highlight)

    override fun update(node: LiquidGlassHighlightNode) {
        node.shape = shape
        node.highlight = highlight
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "liquidGlassHighlight"
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LiquidGlassHighlightElement) return false
        return shape == other.shape && highlight == other.highlight
    }

    override fun hashCode(): Int = 31 * shape.hashCode() + highlight.hashCode()
}

private class LiquidGlassHighlightNode(
    var shape: () -> Shape,
    var highlight: () -> LiquidGlassHighlight?,
) : DrawModifierNode, Modifier.Node() {
    override val shouldAutoInvalidate: Boolean = false

    private var highlightLayer: GraphicsLayer? = null
    private val paint = Paint().apply {
        style = PaintingStyle.Stroke
        isAntiAlias = true
    }
    private var clipPath: Path? = null
    private var defaultShader: Any? = null
    private var ambientShader: Any? = null
    private var lastSize = Size.Unspecified
    private var lastOutline: Outline? = null
    private var lastHighlight: LiquidGlassHighlight? = null

    private fun ensureLayer(): GraphicsLayer = highlightLayer ?: requireGraphicsContext().createGraphicsLayer().also {
        highlightLayer = it
    }

    private fun highlightConfigChanged(prev: LiquidGlassHighlight?, curr: LiquidGlassHighlight): Boolean {
        if (prev == null) return true
        return prev.width != curr.width ||
            prev.blurRadius != curr.blurRadius ||
            prev.mode != curr.mode ||
            prev.color != curr.color ||
            prev.falloff != curr.falloff ||
            prev.darkWeight != curr.darkWeight ||
            highlightLightChanged(prev.lightDirection, curr.lightDirection)
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        // 定向角光依赖 API 33+ RuntimeShader；旧系统直接跳过，由降级渐变描边渲染自然轮廓而非整圈实白边框。
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val current = highlight() ?: return
        if (current.alpha <= 0.001f || current.width.value <= 0f || size.width <= 0f || size.height <= 0f) return
        val layer = ensureLayer()

        val outline = shape().createOutline(size, layoutDirection, this)
        val path = if (outline is Outline.Rounded) {
            clipPath ?: Path().also { clipPath = it }
        } else null
        val dirty = size != lastSize || outline != lastOutline || highlightConfigChanged(lastHighlight, current)
        if (dirty) {
            configurePaint(current, outline)
            val safeSize = IntSize(
                ceil(size.width).toInt().coerceAtLeast(1) + 2,
                ceil(size.height).toInt().coerceAtLeast(1) + 2,
            )
            layer.record(safeSize) {
                translate(1f, 1f) {
                    val canvas = drawContext.canvas
                    canvas.save()
                    canvas.clipOutlineCompat(outline, path)
                    canvas.drawOutline(outline, paint)
                    canvas.restore()
                }
            }
            lastSize = size
            lastOutline = outline
            lastHighlight = current
        }
        layer.alpha = current.alpha.coerceIn(0f, 1f)
        layer.blendMode = current.blendMode
        translate(-1f, -1f) {
            drawLayer(layer)
        }
    }

    private fun DrawScope.configurePaint(highlight: LiquidGlassHighlight, outline: Outline) {
        paint.color = highlight.color
        val strokePx = ceil(highlight.width.toPx().coerceAtMost(size.minDimension * 0.5f)) * 2f
        paint.strokeWidth = strokePx.coerceAtLeast(1f)
        val blurPx = highlight.blurRadius.toPx()
        paint.asFrameworkPaint().maskFilter = if (blurPx > 0.01f) {
            BlurMaskFilter(blurPx, BlurMaskFilter.Blur.NORMAL)
        } else null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val radii = extractCornerRadii(outline, size)
            val shader = when (highlight.mode) {
                LiquidGlassHighlightMode.DEFAULT_PLUS -> {
                    val s = (defaultShader as? RuntimeShader)
                        ?: RuntimeShader(LIQUID_HIGHLIGHT_DEFAULT_SHADER).also { defaultShader = it }
                    s.setFloatUniform("size", size.width, size.height)
                    s.setFloatUniform("cornerRadii", radii)
                    s.setColorUniform("color", highlight.color.copy(alpha = 1f).toArgb())
                    s.setFloatUniform("lightDirection", highlight.lightDirection.x, highlight.lightDirection.y)
                    s.setFloatUniform("falloff", highlight.falloff)
                    s
                }
                LiquidGlassHighlightMode.AMBIENT -> {
                    val s = (ambientShader as? RuntimeShader)
                        ?: RuntimeShader(LIQUID_HIGHLIGHT_AMBIENT_SHADER).also { ambientShader = it }
                    s.setFloatUniform("size", size.width, size.height)
                    s.setFloatUniform("cornerRadii", radii)
                    s.setFloatUniform("lightDirection", highlight.lightDirection.x, highlight.lightDirection.y)
                    s.setFloatUniform("falloff", highlight.falloff)
                    s.setFloatUniform("darkWeight", highlight.darkWeight)
                    s
                }
            }
            paint.shader = shader
        } else {
            paint.shader = null
        }
    }

    override fun onDetach() {
        highlightLayer?.let { requireGraphicsContext().releaseGraphicsLayer(it) }
        highlightLayer = null
        clipPath = null
        defaultShader = null
        ambientShader = null
        lastOutline = null
        lastHighlight = null
        lastSize = Size.Unspecified
    }
}

// endregion

// region Finger-Tracking Radial Touch Spotlight (Kyant0 InteractiveHighlight)

/** 复刻 Kyant0 InteractiveHighlight：按压/拖指时叠加 BlendMode.Plus 径向高光与微亮泛光。 */
internal fun releaseGlow(progress: Float): Float {
    val t = progress.coerceIn(0f, 1f)
    val rise = (t * 7f).coerceAtMost(1f)
    return .76f * rise * (1f - t) * (1f - t)
}

internal class LiquidTouchSpotlight {
    private val runtimeShader: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching { RuntimeShader(COLOROS_TOUCH_SPOTLIGHT_SHADER) }.getOrNull()
    } else null

    fun draw(
        scope: DrawScope,
        outline: Outline,
        progress: Float,
        touch: Offset?,
        isDark: Boolean,
        release: Float = 0f,
        intensity: Float = 1f,
    ) {
        val clamped = maxOf(progress, releaseGlow(release)).coerceIn(0f, 1f) * intensity.coerceIn(0f, 1f)
        if (clamped <= 0.001f || scope.size.width <= 0f || scope.size.height <= 0f) return
        val washAlpha = (if (isDark) 0.040f else 0.024f) * clamped
        val spotIntensity = (if (isDark) 0.130f else 0.088f) * clamped
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && runtimeShader is RuntimeShader) {
            scope.drawOutline(outline, Color.White.copy(alpha = washAlpha), blendMode = BlendMode.Plus)
            val point = touch ?: Offset(scope.size.width * 0.5f, scope.size.height * 0.5f)
            val radius = (scope.size.minDimension * (.92f + 1.65f * release)).coerceAtLeast(1f)
            val lightHeight = (radius * 0.42f).coerceAtLeast(18f)
            runtimeShader.setFloatUniform(
                "u_lightPosRadiusIntensity",
                point.x.coerceIn(0f, scope.size.width),
                point.y.coerceIn(0f, scope.size.height),
                radius,
                spotIntensity,
            )
            runtimeShader.setFloatUniform("u_lightColorAmbient", 1f, 1f, 1f, 0.16f)
            runtimeShader.setFloatUniform("u_lightingParams", 0.84f, lightHeight, 0.014f, 0.90f)
            scope.drawOutline(outline, ShaderBrush(runtimeShader), blendMode = BlendMode.Plus)
        } else {
            scope.drawOutline(outline, Color.White.copy(alpha = (washAlpha + spotIntensity * 0.55f)), blendMode = BlendMode.Plus)
        }
    }
}

// endregion

private const val LIQUID_HIGHLIGHT_DEFAULT_SHADER = """
uniform float2 size;
uniform float4 cornerRadii;
layout(color) uniform half4 color;
uniform float2 lightDirection;
uniform float falloff;

$COLOROS_G2_MATH_AGSL

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = coord - halfSize;
    float radius = coRadiusAt(centeredCoord, cornerRadii);
    float gradRadius = min(radius * 1.35, min(halfSize.x, halfSize.y));
    float2 grad = coGradSdG2RoundedRect(centeredCoord, halfSize, gradRadius);
    float d = dot(grad, lightDirection);
    float base = smoothstep(0.02, 0.78, abs(d));
    float intensity = base > 0.001 ? exp2(log2(max(base, CO_EPS)) * falloff) : 0.0;
    intensity = clamp(intensity + coDither(coord, 0.55) * step(0.004, intensity), 0.0, 1.0);
    return color * half(intensity);
}
"""

private const val LIQUID_HIGHLIGHT_AMBIENT_SHADER = """
uniform float2 size;
uniform float4 cornerRadii;
uniform float2 lightDirection;
uniform float falloff;
uniform float darkWeight;

$COLOROS_G2_MATH_AGSL

half4 main(float2 coord) {
    float2 halfSize = size * 0.5;
    float2 centeredCoord = coord - halfSize;
    float radius = coRadiusAt(centeredCoord, cornerRadii);
    float gradRadius = min(radius * 1.35, min(halfSize.x, halfSize.y));
    float2 grad = coGradSdG2RoundedRect(centeredCoord, halfSize, gradRadius);
    float d = dot(grad, lightDirection);
    float brightBase = smoothstep(0.02, 0.74, d);
    float darkBase = smoothstep(0.02, 0.74, -d);
    float bright = brightBase > 0.001 ? exp2(log2(max(brightBase, CO_EPS)) * falloff) : 0.0;
    float dark = darkBase > 0.001 ? exp2(log2(max(darkBase, CO_EPS)) * max(falloff * 0.85, 1.1)) * darkWeight : 0.0;
    float dither = coDither(coord, 0.55) * step(0.004, bright + dark);
    bright = clamp(bright + dither, 0.0, 1.0);
    dark = clamp(dark + dither, 0.0, 1.0);
    float a = clamp(max(bright, bright + dark), 0.0, 1.0);
    return half4(half(bright), half(bright), half(bright), half(a));
}
"""
