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
 * Modified 2026-11-02 for Moying:
 * Adapted rounded-rect SDF, analytical gradient, circular lens profile and
 * directional highlight from Kyant0/AndroidLiquidGlass,
 * commit 65ab177e90e5c1d8c62e70cf7755841982da65f6,
 * backdrop/src/commonMain/kotlin/com/kyant/backdrop/internal/Shaders.kt.
 * Added a moving inner lens, touch optics, restrained Fresnel/environment
 * lighting, three-tap dispersion and padded Android RenderEffect binding.
 * Revised 2026-11-03: use the refraction and highlight algorithms verified
 * byte-for-byte against the supplied Backdrop Catalog APK, with its original
 * seven-tap dispersion. Keep Moying geometry, touch/release animation and
 * shared GPU rendering lifecycle unchanged.
 */
package com.moying.app

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb

internal interface NavigationGlassEffect {
    val effect: androidx.compose.ui.graphics.RenderEffect

    /** 输入：像素尺寸、胶囊和触点；输出：更新 GPU 材质，不创建位图或重编译 Shader。 */
    fun update(size: Size, padding: Float, capsule: Rect, touch: Offset, press: Float,
        cornerRadii: FloatArray? = null, selectionLens: Boolean = true, surfaceTint: Color? = null,
        releaseProgress: Float = 0f,
        tuning: GlassTuning = GlassTuning.Default,
        lightDirection: Offset = Offset(Theme.NavGlass.LightX, Theme.NavGlass.LightY),
        panelExpansion: Float = 1f,
        externalHighlight: Boolean = false,
        capsuleCornerRadius: Float? = null)
}

internal fun createNavigationGlassEffect(
    density: Float,
    style: CatalogGlassStyle = CatalogGlassStyle.DEFAULT,
    reading: DockReading = DockReading.NONE,
): NavigationGlassEffect? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching { Api33NavigationGlassEffect(density, style, reading) }.getOrNull()
    } else null

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal object SharedNavigationGlassProgram {
    // 导航、卡片和视频共用程序；绑定全部 uniforms 后立即快照，效果互不串扰。
    val shader = RuntimeShader(NAVIGATION_GLASS_SHADER)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private data class IdleGlassEffectKey(
    val style: CatalogGlassStyle,
    val reading: DockReading,
    val density: Float,
    val width: Float,
    val height: Float,
    val padding: Float,
    val r0: Float,
    val r1: Float,
    val r2: Float,
    val r3: Float,
    val tintArgb: Int,
    val tuning: GlassTuning,
    val lightX: Float,
    val lightY: Float,
    val panelExpansion: Float,
    val dark: Boolean,
    val externalHighlight: Boolean,
)

/** 静止态玻璃效果共享缓存：同尺寸同参数的海报/滚动卡片复用同一不可变 Skia RenderEffect，避免滑屏时反复创建滤镜。 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object SharedIdleGlassEffects {
    private const val MAX_ENTRIES = 64
    private val cache = object : LinkedHashMap<IdleGlassEffectKey, androidx.compose.ui.graphics.RenderEffect>(80, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<IdleGlassEffectKey, androidx.compose.ui.graphics.RenderEffect>?): Boolean =
            size > MAX_ENTRIES
    }

    @Synchronized
    fun getOrCreate(
        key: IdleGlassEffectKey,
        create: () -> androidx.compose.ui.graphics.RenderEffect,
    ): androidx.compose.ui.graphics.RenderEffect = cache[key] ?: create().also { cache[key] = it }
}

/** 输入：屏幕密度；输出：导航、卡片和视频共用的 Catalog GPU 模糊，不做 CPU 采样。 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun createNavigationGlassBlur(density: Float, style: CatalogGlassStyle = CatalogGlassStyle.DEFAULT,
    progress: Float = 0f, tuning: GlassTuning = GlassTuning.Default, panelExpansion: Float = 1f): RenderEffect? {
    val radius = catalogBlurRadius(style, progress, tuning, panelExpansion) * density
    return if (radius > 0f) RenderEffect.createBlurEffect(radius, radius, Shader.TileMode.CLAMP) else null
}

/** 输入：已完整绑定的程序与模糊；输出：独立 uniform 快照、先模糊后折射的滤镜链。 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun snapshotNavigationGlassFilter(shader: RuntimeShader, blur: RenderEffect?): RenderEffect {
    val lens = RenderEffect.createRuntimeShaderEffect(shader, "content")
    return if (blur == null) lens else RenderEffect.createChainEffect(lens, blur)
}

/** 光学底色混合强度：默认保持水感晶莹通透，同时随用户透明度滑块与场景预设单调响应。 */
internal fun opticalTintAlpha(
    style: CatalogGlassStyle,
    tuning: GlassTuning,
    panelExpansion: Float = 1f,
): Float {
    val base = tuning.tintStrength
    return when (style) {
        CatalogGlassStyle.DEFAULT -> Theme.NavGlass.TintAlpha * 0.52f
        CatalogGlassStyle.BOTTOM_TABS -> base * 0.40f
        CatalogGlassStyle.SCROLL -> base * 0.44f
        CatalogGlassStyle.OSHIN_CONTROL -> base * 0.36f
        CatalogGlassStyle.OSHIN_PANEL -> base * (0.44f + 0.16f * panelExpansion.coerceIn(0f, 1f))
        CatalogGlassStyle.OSHIN_POSTER -> base * 0.20f
        else -> 0f
    }
}

/** 光学透镜几何约束结果：完整保留 Kyant0 厚玻璃圆弧折射与 3D 体积感，同时在极窄小尺寸控件上避免越轴畸变。 */
internal data class OpticalLensGeometry(
    val lensHeightPx: Float,
    val refractionAmountPx: Float,
    val capsuleLensHeightPx: Float,
    val capsuleRefractionPx: Float,
)

internal fun resolveOpticalLensGeometry(
    style: CatalogGlassStyle,
    minDimensionPx: Float,
    density: Float,
    tuning: GlassTuning,
    panelExpansion: Float = 1f,
    sliderScale: Float = 1f,
    pressure: Float = 0f,
    selectionLens: Boolean = false,
): OpticalLensGeometry {
    val tunable = style.isTunable
    val lensScale = if (tunable) tuning.refraction / GlassTuning.Default.refraction else 1f
    val safeMinDim = minDimensionPx.coerceAtLeast(1f)
    val lensHeight = when (style) {
        CatalogGlassStyle.BOTTOM_TABS -> minOf(Theme.NavGlass.LensEdge.value * density, safeMinDim * 0.44f)
        CatalogGlassStyle.SCROLL -> minOf(Theme.CatalogGlass.ScrollLensHeight.value * density, safeMinDim * 0.42f)
        CatalogGlassStyle.PLAYGROUND -> safeMinDim * Theme.CatalogGlass.PlaygroundLensFraction
        CatalogGlassStyle.OSHIN_CONTROL -> minOf(12f * density, safeMinDim * 0.42f)
        CatalogGlassStyle.OSHIN_PANEL -> minOf(12f * (1f + panelExpansion) * density, safeMinDim * 0.36f)
        CatalogGlassStyle.OSHIN_POSTER -> minOf(12f * density, safeMinDim * .12f)
        CatalogGlassStyle.SLIDER_THUMB -> Theme.CatalogGlass.SliderLensHeight.value * density * sliderScale * pressure
        CatalogGlassStyle.SLIDER_TRACK -> 0f
        else -> minOf(Theme.NavGlass.LensEdge.value * density, safeMinDim * 0.44f)
    }
    val rawAmount = when (style) {
        CatalogGlassStyle.SCROLL, CatalogGlassStyle.BOTTOM_TABS -> Theme.GlassTuning.MaxRefraction.value * density * tuning.refraction
        CatalogGlassStyle.PLAYGROUND -> safeMinDim * Theme.CatalogGlass.PlaygroundRefractionFraction
        CatalogGlassStyle.OSHIN_CONTROL -> 24f * density * lensScale
        CatalogGlassStyle.OSHIN_PANEL -> 24f * (1f + panelExpansion) * density * lensScale
        CatalogGlassStyle.OSHIN_POSTER -> minOf(24f * density, safeMinDim * .16f) * lensScale
        CatalogGlassStyle.SLIDER_THUMB -> Theme.CatalogGlass.SliderRefraction.value * density * sliderScale * pressure
        CatalogGlassStyle.SLIDER_TRACK -> 0f
        else -> Theme.NavGlass.RefractionPixels.value * density
    }
    // 完整保留原版厚玻璃折射位移（如 22dp/24dp/48dp），仅对极小尺寸表面施加温和安全上限防止越界撕裂。
    val amountCapFactor = when (style) {
        CatalogGlassStyle.BOTTOM_TABS -> 1.85f
        CatalogGlassStyle.SCROLL, CatalogGlassStyle.OSHIN_CONTROL, CatalogGlassStyle.OSHIN_PANEL -> 2.05f
        else -> Float.POSITIVE_INFINITY
    }
    val safeAmount = if (amountCapFactor.isFinite()) {
        rawAmount.coerceAtMost(lensHeight * amountCapFactor)
    } else rawAmount
    val capsuleLensHeight = minOf(Theme.NavGlass.CapsuleLensEdge.value * density, safeMinDim * 0.32f)
    val rawCapsuleRefraction = if (selectionLens) Theme.NavGlass.CapsuleRefraction.value * density * lensScale else 0f
    val safeCapsuleRefraction = rawCapsuleRefraction.coerceAtMost(capsuleLensHeight * 1.65f)
    return OpticalLensGeometry(
        lensHeightPx = lensHeight,
        refractionAmountPx = safeAmount,
        capsuleLensHeightPx = capsuleLensHeight,
        capsuleRefractionPx = safeCapsuleRefraction,
    )
}

/** 恢复静息态克制边缘棱镜微光（仅作用于曲边折射角，中心读区保持零色散）并在按压/拖拽时随压力绽放。 */
internal fun resolveOpticalDispersion(
    style: CatalogGlassStyle,
    pressure: Float,
    capsuleStrength: Float = 0f,
): Float {
    val p = pressure.coerceIn(0f, 1f)
    val cap = capsuleStrength.coerceIn(0f, 1f)
    return when (style) {
        CatalogGlassStyle.SLIDER_THUMB -> Theme.NavGlass.ChromaticSplit
        CatalogGlassStyle.BOTTOM_TABS -> (0.28f * cap + 0.72f * p).coerceIn(0f, 1.0f)
        CatalogGlassStyle.OSHIN_CONTROL -> (0.16f + 0.70f * p).coerceIn(0f, 0.86f)
        CatalogGlassStyle.SCROLL, CatalogGlassStyle.OSHIN_PANEL -> (0.12f + 0.73f * p).coerceIn(0f, 0.85f)
        else -> 0f
    }
}

/** 计算底栏选中滑块内透镜的同心圆角：胶囊主题保持完整半圆，纸媒/剧场等方圆主题贴合外框同心收敛。 */
internal fun resolveDockCapsuleCornerPx(
    dockRadiusPx: Float,
    dockHeightPx: Float,
    insetPx: Float,
    capsuleHeightPx: Float,
    minCornerPx: Float,
): Float {
    val halfCapsule = (capsuleHeightPx * 0.5f).coerceAtLeast(0f)
    if (dockHeightPx <= 0f || dockRadiusPx >= dockHeightPx * 0.49f) return halfCapsule
    val concentric = dockRadiusPx - insetPx * 0.5f
    return concentric.coerceIn(minCornerPx.coerceAtMost(halfCapsule), halfCapsule)
}

/** 计算传入 AGSL 内透镜的合法圆角半径：未指定时默认取胶囊短边一半（半圆胶囊），指定时安全裁剪至短边一半内。 */
internal fun resolveShaderCapsuleCornerRadius(capsule: Rect, requestedRadius: Float?): Float {
    val maxRadius = (minOf(capsule.width, capsule.height) * 0.5f).coerceAtLeast(0f)
    return (requestedRadius ?: maxRadius).coerceIn(0f, maxRadius)
}

/** 输入：局部像素几何、触点、可选胶囊和底色；输出：绑定同一套导航玻璃光学参数。 */
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal fun bindNavigationGlassUniforms(
    shader: RuntimeShader,
    density: Float,
    size: Size,
    padding: Float,
    capsule: Rect,
    touch: Offset,
    press: Float,
    cornerRadii: FloatArray?,
    selectionLens: Boolean,
    surfaceTint: Color?,
    releaseProgress: Float = 0f,
    style: CatalogGlassStyle = CatalogGlassStyle.DEFAULT,
    tuning: GlassTuning = GlassTuning.Default,
    lightDirection: Offset = Offset(Theme.NavGlass.LightX, Theme.NavGlass.LightY),
    panelExpansion: Float = 1f,
    externalHighlight: Boolean = false,
    capsuleCornerRadius: Float? = null,
    reading: DockReading = DockReading.NONE,
) {
    val isBottomTabs = style == CatalogGlassStyle.BOTTOM_TABS
    // 与采样分辨率同步，包括半分辨率模糊。共享程序的非底栏调用也必须重置此值。
    shader.setFloatUniform("dockReading", reading.mode, density,
        if (Theme.isDark) 0f else 1f, dockInkRange(Theme.isDark))
    val tunable = style.isTunable
    val lensScale = if (tunable) tuning.refraction / GlassTuning.Default.refraction else 1f
    shader.setFloatUniform("size", size.width, size.height)
    shader.setFloatUniform("padding", padding)
    if (cornerRadii == null) {
        val radius = size.height / 2f
        shader.setFloatUniform("cornerRadii", radius, radius, radius, radius)
    } else shader.setFloatUniform("cornerRadii", cornerRadii)
    shader.setFloatUniform("capsule", capsule.left, capsule.top, capsule.right, capsule.bottom)
    shader.setFloatUniform("capsuleCornerRadius", resolveShaderCapsuleCornerRadius(capsule, capsuleCornerRadius))
    shader.setFloatUniform("touch", touch.x, touch.y)
    shader.setFloatUniform("press", press.coerceIn(0f, Theme.NavGlass.MaxPress))
    shader.setFloatUniform("releaseProgress", releaseProgress.coerceIn(0f, 1f))
    shader.setFloatUniform("releaseAmplitude", Theme.NavGlass.ReleaseAmplitude.value * density * lensScale)
    shader.setFloatUniform("releaseRadius", Theme.NavGlass.ReleaseRadius.value * density)
    val pressure = press.coerceIn(0f, 1f)
    val minDimension = minOf(size.width, size.height)
    val sliderScale = (size.height / (Theme.CatalogGlass.SliderNominalHeight.value * density)).coerceAtMost(1f)
    val geometry = resolveOpticalLensGeometry(
        style = style,
        minDimensionPx = minDimension,
        density = density,
        tuning = tuning,
        panelExpansion = panelExpansion,
        sliderScale = sliderScale,
        pressure = pressure,
        selectionLens = selectionLens,
    )
    shader.setFloatUniform("refractionHeight", geometry.lensHeightPx)
    shader.setFloatUniform("refractionAmount", geometry.refractionAmountPx)
    shader.setFloatUniform("depthEffect", when (style) {
        CatalogGlassStyle.PLAYGROUND, CatalogGlassStyle.OSHIN_POSTER -> 1f
        CatalogGlassStyle.OSHIN_PANEL -> panelExpansion
        CatalogGlassStyle.OSHIN_CONTROL -> 0.22f
        CatalogGlassStyle.BOTTOM_TABS -> 0.18f
        CatalogGlassStyle.SCROLL -> 0.14f
        else -> 0f
    })
    shader.setFloatUniform("capsuleRefraction", geometry.capsuleRefractionPx)
    shader.setFloatUniform("capsuleLensHeight", geometry.capsuleLensHeightPx)
    val capsuleStrength = if (isBottomTabs) maxOf(Theme.BottomTabsGlass.RestLensStrength, pressure) else pressure
    shader.setFloatUniform("capsuleStrength", capsuleStrength)
    val dynamicDispersion = resolveOpticalDispersion(style, pressure, capsuleStrength)
    shader.setFloatUniform("dispersion", dynamicDispersion)
    val highlightWidth = if (tunable) Theme.GlassTuning.HighlightWidth else Theme.NavGlass.SpecularWidth
    shader.setFloatUniform("highlightWidth", highlightWidth.value * density)
    shader.setFloatUniform("highlight", if (externalHighlight) 0f else when (style) {
        CatalogGlassStyle.PLAYGROUND -> Theme.CatalogGlass.PlainHighlight
        CatalogGlassStyle.SLIDER_THUMB -> Theme.CatalogGlass.AmbientHighlight * pressure
        CatalogGlassStyle.BOTTOM_TABS, CatalogGlassStyle.SCROLL -> Theme.GlassTuning.Highlight * (tuning.highlight * 2f)
        CatalogGlassStyle.OSHIN_CONTROL -> Theme.CatalogGlass.AmbientHighlight * (tuning.highlight * 2f)
        CatalogGlassStyle.OSHIN_PANEL -> Theme.CatalogGlass.PlainHighlight * (tuning.highlight * 2f)
        CatalogGlassStyle.OSHIN_POSTER -> .06f * (tuning.highlight * 2f)
        CatalogGlassStyle.SLIDER_TRACK -> 0f
        else -> Theme.NavGlass.Highlight
    })
    shader.setFloatUniform("plainHighlightWeight", when (style) {
        CatalogGlassStyle.PLAYGROUND -> 1f
        else -> 0f
    })
    shader.setFloatUniform("ambientHighlightWeight", when (style) {
        CatalogGlassStyle.SLIDER_THUMB, CatalogGlassStyle.BOTTOM_TABS, CatalogGlassStyle.SCROLL,
        CatalogGlassStyle.OSHIN_CONTROL, CatalogGlassStyle.OSHIN_PANEL, CatalogGlassStyle.OSHIN_POSTER -> 1f
        else -> 0f
    })
    shader.setFloatUniform("highlightFalloff", Theme.NavGlass.HighlightFalloff)
    // 复刻 Kyant0 vibrancy()：增强透过液态玻璃的底层色彩鲜活度，让浅色与深色背景上的玻璃立体通透感清晰立现。
    val baseSaturation = when (style) {
        CatalogGlassStyle.OSHIN_CONTROL, CatalogGlassStyle.OSHIN_PANEL -> 1.50f
        CatalogGlassStyle.SCROLL, CatalogGlassStyle.BOTTOM_TABS -> 1.42f
        else -> Theme.NavGlass.Saturation
    }
    shader.setFloatUniform("saturation", if (tunable) baseSaturation * (tuning.saturation * 2f) else baseSaturation)
    shader.setFloatUniform("brightness", if (style == CatalogGlassStyle.OSHIN_PANEL && !Theme.isDark) .04f * panelExpansion else 0f)
    shader.setFloatUniform("touchRadius", size.height * Theme.NavGlass.TouchRadius)
    shader.setFloatUniform("touchBulge", Theme.NavGlass.TouchBulge * lensScale)
    shader.setFloatUniform("lightDirection", lightDirection.x, lightDirection.y)
    shader.setFloatUniform("tintAlpha", when (style) {
        CatalogGlassStyle.PLAYGROUND -> surfaceTint?.alpha ?: 0f
        else -> opticalTintAlpha(style, tuning, panelExpansion)
    })
    shader.setColorUniform("tint", (surfaceTint ?: Theme.NavGlass.Tint).toArgb())
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class Api33NavigationGlassEffect(
    private val density: Float,
    private val style: CatalogGlassStyle,
    private val reading: DockReading,
) : NavigationGlassEffect {
    private val shader = SharedNavigationGlassProgram.shader
    private var blur: RenderEffect? = null
    private var previousBlurRadius = Float.NaN
    private var boundEffect: androidx.compose.ui.graphics.RenderEffect? = null
    override val effect get() = checkNotNull(boundEffect)
    private var previousSize = Size.Unspecified
    private var previousPadding = Float.NaN
    private var previousCapsule = Rect.Zero
    private var previousTouch = Offset.Unspecified
    private var previousPress = Float.NaN
    private var previousRelease = Float.NaN
    private var previousRadii: FloatArray? = null
    private var previousSelectionLens = true
    private var previousTint: Color? = null
    private var previousTuning = GlassTuning.Default
    private var previousLight = Offset.Unspecified
    private var previousPanelExpansion = Float.NaN
    private var previousDark: Boolean? = null
    private var previousExternalHighlight: Boolean? = null
    private var previousCapsuleCornerRadius: Float? = null

    override fun update(size: Size, padding: Float, capsule: Rect, touch: Offset, press: Float,
        cornerRadii: FloatArray?, selectionLens: Boolean, surfaceTint: Color?, releaseProgress: Float,
        tuning: GlassTuning, lightDirection: Offset, panelExpansion: Float, externalHighlight: Boolean,
        capsuleCornerRadius: Float?) {
        val currentDark = Theme.isDark
        val radiiUnchanged = if (cornerRadii == null) previousRadii == null else previousRadii?.contentEquals(cornerRadii) == true
        if (size == previousSize && padding == previousPadding && capsule == previousCapsule &&
            touch == previousTouch && press == previousPress && releaseProgress == previousRelease &&
            radiiUnchanged && selectionLens == previousSelectionLens && surfaceTint == previousTint &&
            tuning == previousTuning && lightDirection == previousLight && panelExpansion == previousPanelExpansion &&
            previousDark == currentDark && previousExternalHighlight == externalHighlight &&
            previousCapsuleCornerRadius == capsuleCornerRadius) return
        val idleSharable = !selectionLens && press == 0f && releaseProgress == 0f
        if (idleSharable) {
            val defaultR = size.height / 2f
            val key = IdleGlassEffectKey(
                style = style,
                reading = reading,
                density = density,
                width = size.width,
                height = size.height,
                padding = padding,
                r0 = cornerRadii?.getOrNull(0) ?: defaultR,
                r1 = cornerRadii?.getOrNull(1) ?: defaultR,
                r2 = cornerRadii?.getOrNull(2) ?: defaultR,
                r3 = cornerRadii?.getOrNull(3) ?: defaultR,
                tintArgb = (surfaceTint ?: Theme.NavGlass.Tint).toArgb(),
                tuning = tuning,
                lightX = lightDirection.x,
                lightY = lightDirection.y,
                panelExpansion = panelExpansion,
                dark = Theme.isDark,
                externalHighlight = externalHighlight,
            )
            boundEffect = SharedIdleGlassEffects.getOrCreate(key) {
                bindNavigationGlassUniforms(shader, density, size, padding, Rect.Zero, Offset.Zero, 0f, cornerRadii,
                    false, surfaceTint, 0f, style, tuning, lightDirection, panelExpansion, externalHighlight, null, reading)
                val idleBlur = createNavigationGlassBlur(density, style, 0f, tuning, panelExpansion)
                snapshotNavigationGlassFilter(shader, idleBlur).asComposeRenderEffect()
            }
        } else {
            bindNavigationGlassUniforms(shader, density, size, padding, capsule, touch, press, cornerRadii,
                selectionLens, surfaceTint, releaseProgress, style, tuning, lightDirection, panelExpansion,
                externalHighlight, capsuleCornerRadius, reading)
            // Skia 在创建 ImageFilter 时快照 uniforms；只更新 shader 不会改变已有 effect。
            // 缓存编译后的 shader 和 blur，仅参数改变时重新绑定轻量效果；不创建像素位图。
            val blurRadius = catalogBlurRadius(style, press, tuning, panelExpansion)
            if (blurRadius != previousBlurRadius) {
                blur = createNavigationGlassBlur(density, style, press, tuning, panelExpansion)
                previousBlurRadius = blurRadius
            }
            boundEffect = snapshotNavigationGlassFilter(shader, blur).asComposeRenderEffect()
        }
        previousSize = size
        previousPadding = padding
        previousCapsule = capsule
        previousTouch = touch
        previousPress = press
        previousRelease = releaseProgress
        previousRadii = cornerRadii?.copyOf()
        previousSelectionLens = selectionLens
        previousTint = surfaceTint
        previousTuning = tuning
        previousLight = lightDirection
        previousPanelExpansion = panelExpansion
        previousDark = currentDark
        previousExternalHighlight = externalHighlight
        previousCapsuleCornerRadius = capsuleCornerRadius
    }
}

// 圆弧透镜、七色色散及方向高光来自所附 Backdrop Catalog APK；保留应用原有互动时间线。
internal const val NAVIGATION_GLASS_SHADER = """
uniform shader content;
uniform float4 dockReading;
uniform float2 size;
uniform float padding;
uniform float4 cornerRadii;
uniform float4 capsule;
uniform float capsuleCornerRadius;
uniform float2 touch;
uniform float press;
uniform float releaseProgress;
uniform float releaseAmplitude;
uniform float releaseRadius;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float depthEffect;
uniform float capsuleRefraction;
uniform float capsuleLensHeight;
uniform float capsuleStrength;
uniform float dispersion;
uniform float highlightWidth;
uniform float highlight;
uniform float plainHighlightWeight;
uniform float ambientHighlightWeight;
uniform float highlightFalloff;
uniform float saturation;
uniform float brightness;
uniform float touchRadius;
uniform float touchBulge;
uniform float2 lightDirection;
uniform float tintAlpha;
layout(color) uniform half4 tint;

$COLOROS_G2_MATH_AGSL

float radiusAt(float2 coord, float4 radii) {
    return coRadiusAt(coord, radii);
}

float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
    return coSdG2RoundedRect(coord, halfSize, radius);
}

float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
    return coGradSdG2RoundedRect(coord, halfSize, radius);
}

float circleMap(float x) {
    return 1.0 - sqrt(max(1.0 - x * x, 0.0));
}


// 输入局部坐标和透镜几何；输出原 APK 的圆弧折射位移，中央不发生位移。
float2 catalogLens(float2 point, float2 halfSize, float radius, float sd, float height, float amount) {
    if (height <= 0.0 || amount <= 0.0) return float2(0.0);
    if (-sd >= height) return float2(0.0);
    sd = min(sd, 0.0);
    float d = circleMap(clamp(1.0 - -sd / height, 0.0, 1.0)) * -amount;
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = gradSdRoundedRect(point, halfSize, gradRadius)
        + depthEffect * point / max(length(point), 0.0001);
    grad /= max(length(grad), 0.0001);
    return d * grad;
}

// 输入已合成透镜坐标和色散；输出与原 APK 相同的七色加权采样。
half4 catalogSample(float2 refractedCoord, float2 dispersedCoord) {
    if (dot(dispersedCoord, dispersedCoord) < 0.0001) return content.eval(refractedCoord);
    half4 color = half4(0.0);
    
    half4 red = content.eval(refractedCoord + dispersedCoord);
    color.r += red.r / 3.5;
    color.a += red.a / 7.0;
    
    half4 orange = content.eval(refractedCoord + dispersedCoord * (2.0 / 3.0));
    color.r += orange.r / 3.5;
    color.g += orange.g / 7.0;
    color.a += orange.a / 7.0;
    
    half4 yellow = content.eval(refractedCoord + dispersedCoord * (1.0 / 3.0));
    color.r += yellow.r / 3.5;
    color.g += yellow.g / 3.5;
    color.a += yellow.a / 7.0;
    
    half4 green = content.eval(refractedCoord);
    color.g += green.g / 3.5;
    color.a += green.a / 7.0;
    
    half4 cyan = content.eval(refractedCoord - dispersedCoord * (1.0 / 3.0));
    color.g += cyan.g / 3.5;
    color.b += cyan.b / 3.0;
    color.a += cyan.a / 7.0;
    
    half4 blue = content.eval(refractedCoord - dispersedCoord * (2.0 / 3.0));
    color.b += blue.b / 3.0;
    color.a += blue.a / 7.0;
    
    half4 purple = content.eval(refractedCoord - dispersedCoord);
    color.r += purple.r / 7.0;
    color.b += purple.b / 3.0;
    color.a += purple.a / 7.0;
    
    return color;
}

// 输入原 APK 解析法线；输出连续双边高光（亮瓣/暗瓣柔切，消除直边过零突变）。
float3 catalogHighlight(float2 point, float2 halfSize, float radius, float sd, float2 light) {
    float width = max(highlightWidth, 0.5);
    if (-sd >= width * 1.5) return float3(0.0);
    float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
    float2 grad = gradSdRoundedRect(point, halfSize, gradRadius);
    float d = dot(grad, light);
    float edge = 1.0 - smoothstep(width * 0.5, width * 1.5, max(-sd, 0.0));
    // 明暗双瓣分别独立做高次幂收敛：亮瓣聚焦迎光圆角不画白框，暗瓣在浅色亮底上保留清晰的玻璃厚度阴影棱。
    float bright = pow(smoothstep(0.04, 0.62, d), highlightFalloff);
    float dark = pow(smoothstep(0.04, 0.65, -d), 1.45) * 0.48;
    float total = bright + dark;
    float tone = total > 0.0001 ? ((bright / total) * 0.90) : 0.45;
    float lobe = clamp(total, 0.0, 1.0);
    return float3(tone, edge * lobe, edge);
}

half4 main(float2 coord) {
    float2 point = coord - padding;
    float2 halfSize = size * 0.5;
    float2 centered = point - halfSize;
    float radius = min(radiusAt(centered, cornerRadii), min(halfSize.x, halfSize.y));
    float sd = sdRoundedRect(centered, halfSize, radius);
    float mask = 1.0 - smoothstep(-0.75, 0.75, sd);
    if (mask <= 0.0) return half4(0.0);
    float2 mappedPoint = point;
    float mappedRadius = radius;
    float mappedSd = sd;
    float2 dispersedCoord = float2(0.0);
    float3 capsuleLight = float3(0.0);
    // 保留 3D 投影光向量在 XY 平面内的长度（<=1），平放过零时高光自然柔和衰减，不因强制归一化制造 180° 跳变。
    float2 rawLight = lightDirection + (touch / max(size, float2(1.0)) - 0.5) * press;
    float rawLightLen = length(rawLight);
    float2 light = rawLightLen > 1.0 ? (rawLight / rawLightLen) : rawLight;
    if (capsuleRefraction > 0.0) {
        float2 capsuleHalf = (capsule.zw - capsule.xy) * 0.5;
        float2 capsulePoint = point - (capsule.xy + capsule.zw) * 0.5;
        float capRadius = min(capsuleCornerRadius, min(capsuleHalf.x, capsuleHalf.y));
        float csd = sdRoundedRect(capsulePoint, capsuleHalf, capRadius);
        float capsuleMask = 1.0 - smoothstep(-0.75, 0.75, csd);
        if (capsuleMask > 0.0) {
            float2 displacement = catalogLens(capsulePoint, capsuleHalf, capRadius, csd,
                capsuleLensHeight, capsuleRefraction * capsuleStrength);
            mappedPoint += displacement;
            float2 mappedCentered = mappedPoint - halfSize;
            mappedRadius = min(radiusAt(mappedCentered, cornerRadii), min(halfSize.x, halfSize.y));
            mappedSd = sdRoundedRect(mappedCentered, halfSize, mappedRadius);
            if (dispersion != 0.0) {
                float dispersionIntensity = dispersion * ((capsulePoint.x * capsulePoint.y) / max(capsuleHalf.x * capsuleHalf.y, 1.0));
                dispersedCoord = displacement * dispersionIntensity;
            }
            if (highlight > 0.0) capsuleLight = catalogHighlight(capsulePoint, capsuleHalf, capRadius, csd, light);
            capsuleLight.y *= capsuleMask * capsuleStrength;
            capsuleLight.z *= capsuleMask * capsuleStrength;
        }
    }
    // 两层仅合成坐标，沿用现有一次 GPU 材质绘制，前景图标与文字不参与采样。
    float2 mappedCentered = mappedPoint - halfSize;
    float2 shellDisplacement = catalogLens(mappedCentered, halfSize, mappedRadius, mappedSd, refractionHeight, refractionAmount);
    mappedPoint += shellDisplacement;
    if (dispersion != 0.0) {
        dispersedCoord += shellDisplacement * dispersion * ((mappedCentered.x * mappedCentered.y) / max(halfSize.x * halfSize.y, 1.0));
    }
    float2 displacement = mappedPoint - point;
    float2 fromTouch = point - touch;
    if (press != 0.0 && touchBulge != 0.0) {
        float touchFalloff = exp(-dot(fromTouch, fromTouch) / max(touchRadius * touchRadius, 1.0));
        displacement -= fromTouch * touchBulge * press * touchFalloff;
    }
    // 释放后仅扰动触点附近的既有采样坐标；边界与时间端点连续归零，不新增纹理采样。
    if (releaseProgress > 0.0 && releaseProgress < 1.0) {
        float distance = length(fromTouch);
        float radial = distance / max(releaseRadius, 1.0);
        float localEnvelope = max(1.0 - radial, 0.0);
        float temporal = sin(3.14159265 * releaseProgress) * (1.0 - releaseProgress);
        float wave = sin(6.28318531 * (radial - releaseProgress));
        displacement += fromTouch / max(distance, 1.0) * releaseAmplitude * wave * localEnvelope * localEnvelope * temporal;
    }
    float2 sampleCoord = coord + displacement;
    half4 source = catalogSample(sampleCoord, dispersedCoord);
    half3 color = source.rgb;
    half luma = dot(color, half3(0.2126, 0.7152, 0.0722));
    color = mix(half3(luma), color, half(saturation));
    color += half3(half(brightness));
    color = mix(color, tint.rgb, half(tintAlpha));
    float3 shellLight = float3(0.0);
    if (highlight > 0.0) shellLight = catalogHighlight(centered, halfSize, radius, sd, light);
    if (ambientHighlightWeight > 0.0) {
        half3 ambient = mix(color, half3(half(shellLight.x)), half(shellLight.y * highlight));
        ambient = mix(ambient, half3(half(capsuleLight.x)), half(capsuleLight.y * highlight));
        // 极轻的玻璃边缘微光底衬，不勾整圈白边，仅靠折射与定向角光自然界定轮廓。
        ambient += half3(half(shellLight.z * 0.025 * highlight));
        color = mix(color, ambient, half(ambientHighlightWeight));
    }
    float directionalAdd = 1.0 - ambientHighlightWeight - plainHighlightWeight;
    float additive = (shellLight.z + capsuleLight.z) * plainHighlightWeight
        + (shellLight.y + capsuleLight.y) * directionalAdd;
    color += half3(half(additive * highlight));
    color = clamp(color, half3(0.0), half3(1.0));
    // 只校正字形附近过亮或过暗的折射结果。保留已合适的像素、外缘色散和真实背景的运动。
    if (dockReading.x != 0.0) {
        float2 dp = centered / dockReading.y;
        float widthDp = size.x / dockReading.y;
        float weight;
        if (dockReading.x > 0.0) {
            // 双目的地内缩 4dp，独立搜索/助手各占一格。
            float dx = abs(dp.x) - (dockReading.x > 1.0 ? (widthDp - 8.0) * 0.25 : 0.0);
            float glyph = length(float2(dx, dp.y + 9.0) / float2(23.0, 22.0));
            float label = length(float2(dx, dp.y - 13.0) / float2(31.0, 17.0));
            weight = 1.0 - smoothstep(0.59, 1.0, min(glyph, label));
        } else {
            // 迷你播放器：跳过封面，分别保护文字、播放键与关闭键。
            float x = widthDp * 0.5 + (dockReading.x < -1.0 ? -dp.x : dp.x);
            float endDist = widthDp - x;
            float lines = smoothstep(43.0, 55.0, x) * smoothstep(87.0, 100.0, endDist)
                * (1.0 - smoothstep(15.0, 25.0, abs(dp.y)));
            float playKey = length(float2(endDist - 71.0, dp.y)) / 21.0;
            float closeKey = length(float2(endDist - 25.0, dp.y)) / 18.0;
            weight = max(lines, 1.0 - smoothstep(0.52, 1.0, min(playKey, closeKey)));
        }
        float3 paper = float3(dockReading.z);
        float3 diff = float3(color) - paper;
        float distanceToPaper = sqrt(dot(diff * diff, float3(0.2126, 0.7152, 0.0722)));
        float correction = max(0.0, 1.0 - dockReading.w / max(distanceToPaper, 0.001));
        color = mix(color, half3(paper), half(weight * correction));
    }
    half alpha = half(mask);
    return half4(color * alpha, alpha);
}
"""
