package com.moying.app

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.neverEqualPolicy
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil

/** 布局和绘制共用局部坐标。按钮、面板和可选的第三个按钮共用一层玻璃。 */
@Stable
internal class LiquidMorphGeometry(val buttonRow: Boolean = false) {
    var anchorLocal: Rect = Rect.Zero
    var anchorRadiusPx: Float = 0f
    var panelLocal: Rect = Rect.Zero
    var panelRadiusPx: Float = 0f
    // Optional third capsule in a row. A zero-width rectangle disables its contribution.
    var thirdLocal: Rect = Rect.Zero
    var thirdFilletPx: Float = 0f
    var overlapFilletPx: Float = 0f
    var expansion: Float = 0f
    var active: Boolean = false
}

// Scrolling a stationary row changes the backdrop origin, but not its optical filter.
private data class ButtonRowOptics(
    val first: Rect, val second: Rect, val third: Rect,
    val leftJoin: Float, val rightJoin: Float,
    val light: Offset, val tint: Color, val tuning: GlassTuning, val dark: Boolean,
)

/** One smooth union allows a moving button to sink into its panel without a seam. */
@Composable
internal fun LiquidMorphGlassSurface(
    geometry: LiquidMorphGeometry,
    beforeDraw: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val backdrop = LocalAmbientBackdrop.current
    val density = LocalDensity.current.density
    val tuningState = LocalGlassTuning.current
    val light = LocalGlassLight.current
    val morphEffect = remember(density) { createLiquidMorphEffect(density) }
    val glassLayer = rememberGraphicsLayer()
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy()) }
    var hostBounds by remember { mutableStateOf(Rect.Zero) }
    val surfaceTint = Theme.Colors.Elevated

    Box(
        modifier
            .onGloballyPositioned { placed ->
                coordinates = placed
                hostBounds = Rect(
                    placed.localToRoot(Offset.Zero),
                    Size(placed.size.width.toFloat(), placed.size.height.toFloat()),
                )
            }
            .drawWithCache {
                val padding = ceil(Theme.NavGlass.SamplePadding.toPx())
                val dimensions = IntSize(
                    ceil(size.width + padding * 2f).toInt().coerceAtLeast(1),
                    ceil(size.height + padding * 2f).toInt().coerceAtLeast(1),
                )
                val fallbackPath = Path()
                var previousRow: ButtonRowOptics? = null
                onDrawBehind {
                    beforeDraw()
                    if (!geometry.active) return@onDrawBehind
                    val curAnchor = geometry.anchorLocal
                    val curAnchorRadius = geometry.anchorRadiusPx
                    val curPanel = geometry.panelLocal
                    val curPanelRadius = geometry.panelRadiusPx
                    val tuning = tuningState.value
                    val clampedExpansion = geometry.expansion.coerceIn(0f, 1f)
                    val sourceCoords = backdrop?.coordinates?.takeIf { it.isAttached }
                    val targetCoords = coordinates?.takeIf { it.isAttached }
                    val sameHierarchy = sourceCoords != null && targetCoords != null &&
                        sourceCoords.findRootCoordinates() === targetCoords.findRootCoordinates()
                    val activeBackdrop = backdrop?.takeIf { it.ready && sameHierarchy && !hostBounds.isEmpty }
                    val activeEffect = morphEffect

                    if (activeEffect != null && activeBackdrop != null && sourceCoords != null && targetCoords != null) {
                        val lightDir = if (tuning.highlight > 0f) light.value
                        else Offset(Theme.NavGlass.LightX, Theme.NavGlass.LightY)
                        val row = if (geometry.buttonRow) ButtonRowOptics(
                            curAnchor, curPanel, geometry.thirdLocal,
                            geometry.overlapFilletPx, geometry.thirdFilletPx,
                            lightDir, surfaceTint, tuning, Theme.isDark,
                        ) else null
                        if (row == null || row != previousRow) {
                            activeEffect.update(
                                padding = padding,
                                geometry = geometry,
                                expansion = clampedExpansion,
                                tint = surfaceTint,
                                tuning = tuning,
                                lightDirection = lightDir,
                            )
                            previousRow = row
                        }
                        if (glassLayer.renderEffect !== activeEffect.effect) {
                            glassLayer.renderEffect = activeEffect.effect
                        }
                        val origin = targetCoords.localPositionOf(sourceCoords, Offset.Zero)
                        val endX = targetCoords.localPositionOf(sourceCoords, Offset(sourceCoords.size.width.toFloat(), 0f))
                        val endY = targetCoords.localPositionOf(sourceCoords, Offset(0f, sourceCoords.size.height.toFloat()))
                        val sx = (endX.x - origin.x) / sourceCoords.size.width.toFloat().coerceAtLeast(1f)
                        val sy = (endY.y - origin.y) / sourceCoords.size.height.toFloat().coerceAtLeast(1f)
                        glassLayer.record(size = dimensions) {
                            clipRect(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat()) {
                                translate(padding + origin.x, padding + origin.y) {
                                    scale(sx, sy, pivot = Offset.Zero) { drawLayer(activeBackdrop.layer) }
                                }
                            }
                        }
                        translate(-padding, -padding) { drawLayer(glassLayer) }
                    } else {
                        // Union the fallback path too. Two translucent fills would darken at their overlap.
                        fallbackPath.reset()
                        fun addSurface(rect: Rect, radius: Float) {
                            if (rect.isEmpty) return
                            val rounded = RoundRect(rect, CornerRadius(radius.coerceAtMost(rect.minDimension / 2f)))
                            if (fallbackPath.isEmpty) fallbackPath.addRoundRect(rounded)
                            else fallbackPath.op(fallbackPath, Path().apply { addRoundRect(rounded) }, PathOperation.Union)
                        }
                        addSurface(curAnchor, curAnchorRadius)
                        addSurface(curPanel, curPanelRadius)
                        addSurface(geometry.thirdLocal, geometry.thirdLocal.height * .5f)
                        drawPath(fallbackPath, surfaceTint.copy(alpha = tuning.translucentOpacity))
                        val rim = Brush.verticalGradient(listOf(Theme.NavGlass.TopRim, Theme.NavGlass.QuietRim, Theme.NavGlass.BottomRim))
                        drawPath(fallbackPath, rim, style = Stroke(Theme.NavGlass.OuterStroke.toPx()))
                    }
                }
            },
    )
}

internal interface LiquidMorphEffect {
    val effect: androidx.compose.ui.graphics.RenderEffect

    fun update(
        padding: Float,
        geometry: LiquidMorphGeometry,
        expansion: Float,
        tint: Color,
        tuning: GlassTuning,
        lightDirection: Offset,
    )
}

private fun createLiquidMorphEffect(density: Float): LiquidMorphEffect? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching { Api33LiquidMorphEffect(density) }.getOrNull()
    } else null

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private object SharedLiquidMorphProgram {
    val shader = RuntimeShader(LIQUID_MORPH_SHADER)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class Api33LiquidMorphEffect(private val density: Float) : LiquidMorphEffect {
    private val shader = SharedLiquidMorphProgram.shader
    private var blur: RenderEffect? = null
    private var previousBlurRadius = Float.NaN
    private var boundEffect: androidx.compose.ui.graphics.RenderEffect? = null
    override val effect get() = checkNotNull(boundEffect)

    override fun update(
        padding: Float,
        geometry: LiquidMorphGeometry,
        expansion: Float,
        tint: Color,
        tuning: GlassTuning,
        lightDirection: Offset,
    ) {
        val anchor = geometry.anchorLocal
        val panel = geometry.panelLocal
        val lensScale = tuning.refraction / GlassTuning.Default.refraction
        val smoothExp = expansion * expansion * (3f - 2f * expansion)
        shader.setFloatUniform("padding", padding)
        shader.setFloatUniform("anchorRect", anchor.left, anchor.top, anchor.right, anchor.bottom)
        shader.setFloatUniform("anchorRadius", geometry.anchorRadiusPx)
        shader.setFloatUniform("panelRect", panel.left, panel.top, panel.right, panel.bottom)
        shader.setFloatUniform("panelRadius", geometry.panelRadiusPx)
        val third = geometry.thirdLocal
        shader.setFloatUniform("thirdRect", third.left, third.top, third.right, third.bottom)
        shader.setFloatUniform("thirdFillet", geometry.thirdFilletPx)
        shader.setFloatUniform("pairFillet", geometry.overlapFilletPx.coerceAtLeast(0f))
        shader.setFloatUniform("expansion", smoothExp)

        // 起点严格对齐顶栏 SCROLL 按钮光学，终点严格对齐展开态 OSHIN_PANEL 面板光学。
        val scrollLensHeight = Theme.CatalogGlass.ScrollLensHeight.value * density
        val panelLensHeight = 24f * density
        val scrollRefraction = Theme.GlassTuning.MaxRefraction.value * density * tuning.refraction
        val panelRefraction = 48f * density * lensScale
        shader.setFloatUniform("scrollLensHeight", scrollLensHeight)
        shader.setFloatUniform("panelLensHeight", panelLensHeight)
        shader.setFloatUniform("scrollRefraction", scrollRefraction)
        shader.setFloatUniform("panelRefraction", panelRefraction)

        shader.setFloatUniform("highlightWidth", Theme.GlassTuning.HighlightWidth.value * density)
        val scrollHighlight = Theme.GlassTuning.Highlight * (tuning.highlight * 2f)
        val panelHighlight = Theme.CatalogGlass.PlainHighlight * (tuning.highlight * 2f)
        shader.setFloatUniform("scrollHighlight", scrollHighlight)
        shader.setFloatUniform("panelHighlight", panelHighlight)

        val satScale = tuning.saturation * 2f
        shader.setFloatUniform("scrollSaturation", Theme.NavGlass.Saturation * satScale)
        shader.setFloatUniform("panelSaturation", 1.5f * satScale)
        shader.setFloatUniform("panelBrightness", if (!Theme.isDark) 0.04f else 0f)
        shader.setFloatUniform("lightDirection", lightDirection.x, lightDirection.y)
        shader.setFloatUniform("scrollTintAlpha", opticalTintAlpha(CatalogGlassStyle.SCROLL, tuning))
        shader.setFloatUniform("panelTintAlpha", opticalTintAlpha(CatalogGlassStyle.OSHIN_PANEL, tuning, 1f))
        shader.setColorUniform("tint", tint.toArgb())

        val scrollBlurDp = catalogBlurRadius(CatalogGlassStyle.SCROLL, 0f, tuning)
        val panelBlurDp = catalogBlurRadius(CatalogGlassStyle.OSHIN_PANEL, 0f, tuning, panelExpansion = 1f)
        val blurPx = (scrollBlurDp + (panelBlurDp - scrollBlurDp) * smoothExp) * density
        if (blurPx != previousBlurRadius) {
            blur = if (blurPx > 0.25f) RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP) else null
            previousBlurRadius = blurPx
        }
        val lens = RenderEffect.createRuntimeShaderEffect(shader, "content")
        val chained = if (blur == null) lens else RenderEffect.createChainEffect(lens, blur!!)
        boundEffect = chained.asComposeRenderEffect()
    }
}

// The panel's material follows the growth of the entire shape, including its moving drop.
private const val LIQUID_MORPH_SHADER = """
uniform shader content;
uniform float padding;
uniform float4 anchorRect;
uniform float anchorRadius;
uniform float4 panelRect;
uniform float panelRadius;
uniform float4 thirdRect;
uniform float thirdFillet;
uniform float pairFillet;
uniform float expansion;
uniform float scrollLensHeight;
uniform float panelLensHeight;
uniform float scrollRefraction;
uniform float panelRefraction;
uniform float highlightWidth;
uniform float scrollHighlight;
uniform float panelHighlight;
uniform float scrollSaturation;
uniform float panelSaturation;
uniform float panelBrightness;
uniform float2 lightDirection;
uniform float scrollTintAlpha;
uniform float panelTintAlpha;
layout(color) uniform half4 tint;

float sdRoundedRect(float2 p, float2 halfSize, float r) {
    float2 q = abs(p) - (halfSize - float2(r));
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

float smin(float a, float b, float k) {
    if (k <= 0.001) return min(a, b);
    float h = max(k - abs(a - b), 0.0) / k;
    return min(a, b) - h * h * k * 0.25;
}

float sdAnchor(float2 p) {
    if (anchorRect.z <= anchorRect.x) return 1e5;
    float2 h = max((anchorRect.zw - anchorRect.xy) * 0.5, float2(0.5));
    float2 c = (anchorRect.xy + anchorRect.zw) * 0.5;
    float r = min(anchorRadius, min(h.x, h.y));
    return sdRoundedRect(p - c, h, r);
}

float sdPanel(float2 p) {
    if (panelRect.z <= panelRect.x) return 1e5;
    float2 h = max((panelRect.zw - panelRect.xy) * 0.5, float2(0.5));
    float2 c = (panelRect.xy + panelRect.zw) * 0.5;
    float r = min(panelRadius, min(h.x, h.y));
    return sdRoundedRect(p - c, h, r);
}

float sdMorph(float2 p) {
    float pairDist = smin(sdAnchor(p), sdPanel(p), pairFillet);
    if (thirdRect.z <= thirdRect.x) return pairDist;
    float2 h = (thirdRect.zw - thirdRect.xy) * 0.5;
    float dC = sdRoundedRect(p - thirdRect.xy - h, h, min(h.x, h.y));
    return smin(pairDist, dC, thirdFillet);
}

float2 gradMorph(float2 p) {
    float eps = 1.25;
    float gx = sdMorph(p + float2(eps, 0.0)) - sdMorph(p - float2(eps, 0.0));
    float gy = sdMorph(p + float2(0.0, eps)) - sdMorph(p - float2(0.0, eps));
    float2 g = float2(gx, gy);
    return g / max(length(g), 0.0001);
}

half4 main(float2 coord) {
    float2 point = coord - padding;
    float sd = sdMorph(point);
    float mask = 1.0 - smoothstep(-0.75, 0.75, sd);
    if (mask <= 0.0) return half4(0.0);

    float panelMix = expansion;
    float2 grad = -sd <= max(max(scrollLensHeight, panelLensHeight), highlightWidth * 1.6)
        ? gradMorph(point) : float2(0.0);
    float lensH = mix(scrollLensHeight, panelLensHeight, panelMix);
    float lensAmt = mix(scrollRefraction, panelRefraction, panelMix);
    float2 disp = float2(0.0);
    if (lensH > 0.0 && lensAmt > 0.0 && -sd < lensH) {
        float t = clamp(1.0 - max(-sd, 0.0) / lensH, 0.0, 1.0);
        float arc = 1.0 - sqrt(max(1.0 - t * t, 0.0));
        disp = -arc * lensAmt * grad;
    }

    float2 sampleCoord = coord + disp;
    half4 source = content.eval(sampleCoord);
    half3 color = source.rgb;
    half luma = dot(color, half3(0.2126, 0.7152, 0.0722));
    float sat = mix(scrollSaturation, panelSaturation, panelMix);
    color = mix(half3(luma), color, half(sat));
    color += half3(half(panelBrightness * panelMix));
    color = mix(color, tint.rgb, half(mix(scrollTintAlpha, panelTintAlpha, panelMix)));

    // 与 NavigationGlassEffect 严格对齐：定向高次幂角光微闪，无整圈白框、零交接色差。
    float hw = max(highlightWidth, 0.5);
    if (-sd < hw * 1.6) {
        float edge = 1.0 - smoothstep(hw * 0.5, hw * 1.5, max(-sd, 0.0));
        float lightLen = length(lightDirection);
        float2 light = lightLen > 1.0 ? (lightDirection / lightLen) : lightDirection;
        float dLight = dot(grad, light);
        float bright = pow(smoothstep(0.04, 0.62, dLight), 1.75);
        float dark = pow(smoothstep(0.04, 0.65, -dLight), 1.45) * 0.48;
        float total = bright + dark;
        float tone = total > 0.0001 ? ((bright / total) * 0.90) : 0.45;
        float falloff = clamp(total, 0.0, 1.0);
        float hl = mix(scrollHighlight, panelHighlight, panelMix);
        color = mix(color, half3(half(tone)), half(edge * falloff * hl));
        color += half3(half(edge * 0.025 * hl));
    }

    color = clamp(color, half3(0.0), half3(1.0));
    half alpha = half(mask);
    return half4(color * alpha, alpha);
}
"""
