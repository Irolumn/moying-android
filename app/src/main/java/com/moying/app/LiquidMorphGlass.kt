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
    usePageBackdrop: Boolean = false,
) {
    val pageBackdrop = if (usePageBackdrop) LocalPageBackdrop.current else null
    val backdrop = LocalAmbientBackdrop.current
    val density = LocalDensity.current.density
    val tuningState = LocalGlassTuning.current
    val light = LocalGlassLight.current
    val morphEffect = remember(density) { createLiquidMorphEffect(density) }
    val glassLayer = rememberGraphicsLayer()
    var coordinates by remember { mutableStateOf<LayoutCoordinates?>(null, neverEqualPolicy()) }
    val surfaceTint = Theme.Colors.Elevated

    Box(
        modifier
            .onGloballyPositioned { placed ->
                coordinates = placed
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
                    val targetCoords = coordinates?.takeIf { it.isAttached && it.size.width > 0 && it.size.height > 0 }
                    val activePage = pageBackdrop?.takeIf { it.enabled && it.ready && !it.hostBounds.isEmpty }
                    val sourceCoords = backdrop?.coordinates?.takeIf { it.isAttached }
                    val sameHierarchy = sourceCoords != null && targetCoords != null &&
                        sourceCoords.findRootCoordinates() === targetCoords.findRootCoordinates()
                    val activeAmbient = backdrop?.takeIf { it.ready && sameHierarchy }
                    val activeEffect = morphEffect

                    if (activeEffect != null && targetCoords != null && (activePage != null || (activeAmbient != null && sourceCoords != null))) {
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
                                samplingPage = activePage != null,
                            )
                            previousRow = row
                        }
                        if (glassLayer.renderEffect !== activeEffect.effect) {
                            glassLayer.renderEffect = activeEffect.effect
                        }
                        if (activePage != null) {
                            val rootOrigin = targetCoords.localToRoot(Offset.Zero)
                            val rootEndX = targetCoords.localToRoot(Offset(size.width, 0f))
                            val rootEndY = targetCoords.localToRoot(Offset(0f, size.height))
                            val sx = ((rootEndX.x - rootOrigin.x) / size.width.coerceAtLeast(1f)).coerceAtLeast(.01f)
                            val sy = ((rootEndY.y - rootOrigin.y) / size.height.coerceAtLeast(1f)).coerceAtLeast(.01f)
                            val offsetX = padding + (activePage.hostBounds.left - rootOrigin.x) / sx
                            val offsetY = padding + (activePage.hostBounds.top - rootOrigin.y) / sy
                            glassLayer.record(size = dimensions) {
                                clipRect(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat()) {
                                    translate(offsetX, offsetY) {
                                        scale(1f / sx, 1f / sy, pivot = Offset.Zero) { drawLayer(activePage.pageLayer) }
                                    }
                                }
                            }
                        } else if (activeAmbient != null && sourceCoords != null) {
                            val origin = targetCoords.localPositionOf(sourceCoords, Offset.Zero)
                            val endX = targetCoords.localPositionOf(sourceCoords, Offset(sourceCoords.size.width.toFloat(), 0f))
                            val endY = targetCoords.localPositionOf(sourceCoords, Offset(0f, sourceCoords.size.height.toFloat()))
                            val sx = (endX.x - origin.x) / sourceCoords.size.width.toFloat().coerceAtLeast(1f)
                            val sy = (endY.y - origin.y) / sourceCoords.size.height.toFloat().coerceAtLeast(1f)
                            glassLayer.record(size = dimensions) {
                                clipRect(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat()) {
                                    translate(padding + origin.x, padding + origin.y) {
                                        scale(sx, sy, pivot = Offset.Zero) { drawLayer(activeAmbient.layer) }
                                    }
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
        samplingPage: Boolean = false,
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
        samplingPage: Boolean,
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
        shader.setFloatUniform("scrollSaturation", 1.42f * satScale)
        shader.setFloatUniform("panelSaturation", 1.50f * satScale)
        shader.setFloatUniform("panelBrightness", if (!Theme.isDark) 0.04f else 0f)
        shader.setFloatUniform("lightDirection", lightDirection.x, lightDirection.y)
        val scrollBlurDp = catalogBlurRadius(CatalogGlassStyle.SCROLL, 0f, tuning)
        val panelBlurBase = catalogBlurRadius(CatalogGlassStyle.OSHIN_PANEL, 0f, tuning, panelExpansion = 1f)
        // 实时折射整页海报时，随展开进度平滑加深内部光学雾化，兼顾液态边棱折射与正文清晰可读。
        val panelBlurDp = if (samplingPage) maxOf(panelBlurBase, 8.5f + tuning.blur * 6f) else panelBlurBase
        val blurPx = (scrollBlurDp + (panelBlurDp - scrollBlurDp) * smoothExp) * density
        if (blurPx != previousBlurRadius) {
            blur = if (blurPx > 0.25f) RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP) else null
            previousBlurRadius = blurPx
        }
        val basePanelTint = opticalTintAlpha(CatalogGlassStyle.OSHIN_PANEL, tuning, 1f)
        val resolvedPanelTint = if (samplingPage) {
            // 内容区稳健磨砂着墨（68%–76%），根除底层海报干扰文字，同时让 24dp 外缘透镜保持晶莹立体折射。
            if (Theme.isDark) (basePanelTint + 0.42f).coerceIn(0.68f, 0.76f)
            else (basePanelTint + 0.48f).coerceIn(0.70f, 0.78f)
        } else basePanelTint
        shader.setFloatUniform("scrollTintAlpha", opticalTintAlpha(CatalogGlassStyle.SCROLL, tuning))
        shader.setFloatUniform("panelTintAlpha", resolvedPanelTint)
        shader.setFloatUniform("shadowRadius", if (geometry.buttonRow) 0f else 15f * density)
        shader.setFloatUniform("shadowOffsetY", if (geometry.buttonRow) 0f else 4f * density)
        // 浮起阴影随展开进度平滑消长：落回圆形按钮末帧归零，与静止按钮交接零阴影跳变。
        val baseShadowStrength = if (Theme.isDark) 0.34f else 0.16f
        shader.setFloatUniform("shadowStrength", if (geometry.buttonRow) 0f else baseShadowStrength * smoothExp)
        shader.setColorUniform("tint", tint.toArgb())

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
uniform float shadowRadius;
uniform float shadowOffsetY;
uniform float shadowStrength;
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
    float shadowAlpha = 0.0;
    if (shadowRadius > 0.5 && shadowStrength > 0.001 && mask < 1.0) {
        float shadowSd = sdMorph(point - float2(0.0, shadowOffsetY));
        float fall = 1.0 - smoothstep(0.0, shadowRadius, max(shadowSd, 0.0));
        shadowAlpha = fall * fall * shadowStrength;
    }
    if (mask <= 0.0) return half4(0.0, 0.0, 0.0, half(shadowAlpha));

    float panelMix = expansion;
    float2 grad = -sd <= max(max(scrollLensHeight, panelLensHeight), highlightWidth * 1.8)
        ? gradMorph(point) : float2(0.0);
    float lensH = mix(scrollLensHeight, panelLensHeight, panelMix);
    float lensAmt = mix(scrollRefraction, panelRefraction, panelMix);
    float2 disp = float2(0.0);
    float rimCrystal = 0.0;
    if (lensH > 0.0 && lensAmt > 0.0 && -sd < lensH) {
        float t = clamp(1.0 - max(-sd, 0.0) / lensH, 0.0, 1.0);
        float arc = 1.0 - sqrt(max(1.0 - t * t, 0.0));
        disp = -arc * lensAmt * grad;
        rimCrystal = t * t;
    }

    float2 sampleCoord = coord + disp;
    half3 color;
    if (dot(disp, disp) > 0.25) {
        // 曲边折射棱镜微色散：沿法线折射位移做轻量三通道分离，增强厚玻璃立体通透感。
        float2 split = disp * 0.14;
        half r = content.eval(sampleCoord + split).r;
        half g = content.eval(sampleCoord).g;
        half b = content.eval(sampleCoord - split).b;
        color = half3(r, g, b);
    } else {
        color = content.eval(sampleCoord).rgb;
    }
    half luma = dot(color, half3(0.2126, 0.7152, 0.0722));
    float sat = mix(scrollSaturation, panelSaturation, panelMix);
    color = mix(half3(luma), color, half(sat));
    color += half3(half(panelBrightness * panelMix));
    // 面板曲边透镜带保持更晶莹通透，让外缘折射立体感更醒目，中央内容区保持温和护读底色。
    float effectiveTint = mix(scrollTintAlpha, panelTintAlpha, panelMix) * (1.0 - 0.46 * rimCrystal);
    color = mix(color, tint.rgb, half(effectiveTint));

    // 与 NavigationGlassEffect 严格对齐：定向高次幂角光微闪 + 立体明暗双棱。
    float hw = max(highlightWidth, 0.5);
    if (-sd < hw * 1.8) {
        float edge = 1.0 - smoothstep(hw * 0.45, hw * 1.65, max(-sd, 0.0));
        float lightLen = length(lightDirection);
        float2 light = lightLen > 1.0 ? (lightDirection / lightLen) : lightDirection;
        float dLight = dot(grad, light);
        float bright = pow(smoothstep(0.02, 0.60, dLight), 1.65);
        float dark = pow(smoothstep(0.02, 0.62, -dLight), 1.40) * 0.58;
        float total = bright + dark;
        float tone = total > 0.0001 ? ((bright / total) * 0.94) : 0.47;
        float falloff = clamp(total, 0.0, 1.0);
        float hl = mix(scrollHighlight, panelHighlight, panelMix) * 1.25;
        color = mix(color, half3(half(tone)), half(edge * falloff * hl));
        color += half3(half(edge * 0.032 * hl));
    }

    color = clamp(color, half3(0.0), half3(1.0));
    half alpha = half(mask);
    half outAlpha = alpha + half(shadowAlpha) * (half(1.0) - alpha);
    return half4(color * alpha, outAlpha);
}
"""
