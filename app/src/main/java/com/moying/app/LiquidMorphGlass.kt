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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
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
import kotlin.math.max
import kotlin.math.min

/** 同帧由 CapsulePanelHost 的 Layout 写入、由 LiquidMorphGlassSurface 的 Draw 阶段零重组读取的几何快照。 */
@Stable
internal class LiquidMorphGeometry {
    var anchorLocal: Rect = Rect.Zero
    var anchorRadiusPx: Float = 0f
    var panelLocal: Rect = Rect.Zero
    var panelRadiusPx: Float = 0f
    var fusionRadiusPx: Float = 0f
    var expansion: Float = 0f
    var active: Boolean = false
}

/**
 * 按钮 ↔ 面板「粘连拉丝」液态玻璃融桥渲染层：
 * 光学公式与 NavigationGlassEffect 的 SCROLL（顶栏按钮）和 OSHIN_PANEL（展开面板）严格对齐：
 * 源按钮侧保持 SCROLL 光学、面板侧随展开进度平滑插值到 OSHIN_PANEL、液桥区无缝渐变过渡，杜绝大小变化与交接时的跳色/闪暗。
 */
@Composable
internal fun LiquidMorphGlassSurface(
    geometry: LiquidMorphGeometry,
    progressProvider: () -> Float,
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
                onDrawBehind {
                    progressProvider()
                    if (!geometry.active) return@onDrawBehind
                    val curAnchor = geometry.anchorLocal
                    val curAnchorRadius = geometry.anchorRadiusPx
                    val curPanel = geometry.panelLocal
                    val curPanelRadius = geometry.panelRadiusPx
                    val curFusion = geometry.fusionRadiusPx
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
                        activeEffect.update(
                            padding = padding,
                            anchor = curAnchor,
                            anchorRadius = curAnchorRadius,
                            panel = curPanel,
                            panelRadius = curPanelRadius,
                            fusionRadius = curFusion,
                            expansion = clampedExpansion,
                            tint = surfaceTint,
                            tuning = tuning,
                            lightDirection = lightDir,
                        )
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
                        // API < 33 降级：透明度直接沿用 tuning.translucentOpacity，与 AmbientGlassSurface 完全一致无跳色。
                        val fill = surfaceTint.copy(alpha = tuning.translucentOpacity)
                        val rim = Brush.verticalGradient(listOf(Theme.NavGlass.TopRim, Theme.NavGlass.QuietRim, Theme.NavGlass.BottomRim))
                        val stroke = Theme.NavGlass.OuterStroke.toPx()
                        if (curFusion > 2f) {
                            buildFallbackBridgePath(fallbackPath, curAnchor, curPanel, curFusion)
                            drawPath(fallbackPath, fill)
                            drawPath(fallbackPath, rim, style = Stroke(stroke))
                        }
                        drawRoundRect(fill, curAnchor.topLeft, curAnchor.size, CornerRadius(curAnchorRadius))
                        drawRoundRect(rim, curAnchor.topLeft, curAnchor.size, CornerRadius(curAnchorRadius), style = Stroke(stroke))
                        drawRoundRect(fill, curPanel.topLeft, curPanel.size, CornerRadius(curPanelRadius))
                        drawRoundRect(rim, curPanel.topLeft, curPanel.size, CornerRadius(curPanelRadius), style = Stroke(stroke))
                    }
                }
            },
    )
}

/** 构造凹面贝塞尔液桥轮廓，供 API < 33 降级时呈现按钮向面板拉伸的液态粘连感。 */
private fun buildFallbackBridgePath(path: Path, anchor: Rect, panel: Rect, fusionRadius: Float) {
    path.reset()
    val topRect = if (anchor.center.y <= panel.center.y) anchor else panel
    val bottomRect = if (anchor.center.y <= panel.center.y) panel else anchor
    val gap = (bottomRect.top - topRect.bottom).coerceAtLeast(0f)
    if (fusionRadius <= gap * 1.6f) return
    val neckStrength = ((fusionRadius - gap * 1.6f) / fusionRadius.coerceAtLeast(1f)).coerceIn(0f, 1f)
    val ax = topRect.center.x
    val px = bottomRect.center.x.coerceIn(
        topRect.left - topRect.width * 0.5f,
        topRect.right + topRect.width * 0.5f,
    )
    val halfTop = (topRect.width * 0.38f * (0.45f + 0.55f * neckStrength)).coerceAtLeast(4f)
    val halfBottom = (min(bottomRect.width * 0.34f, topRect.width * 0.72f) * (0.45f + 0.55f * neckStrength)).coerceAtLeast(5f)
    val startY = topRect.bottom - topRect.height * 0.25f
    val endY = bottomRect.top + bottomRect.height * 0.22f
    val midY = (startY + endY) * 0.5f
    val pinch = (0.36f + 0.30f * (1f - neckStrength)).coerceIn(0.25f, 0.72f)
    val midCenterX = (ax + px) * 0.5f
    val waistHalf = min(halfTop, halfBottom) * (1f - pinch)
    path.moveTo(ax - halfTop, startY)
    path.quadraticTo(midCenterX - waistHalf, midY, px - halfBottom, endY)
    path.lineTo(px + halfBottom, endY)
    path.quadraticTo(midCenterX + waistHalf, midY, ax + halfTop, startY)
    path.close()
}

internal interface LiquidMorphEffect {
    val effect: androidx.compose.ui.graphics.RenderEffect

    fun update(
        padding: Float,
        anchor: Rect,
        anchorRadius: Float,
        panel: Rect,
        panelRadius: Float,
        fusionRadius: Float,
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
        anchor: Rect,
        anchorRadius: Float,
        panel: Rect,
        panelRadius: Float,
        fusionRadius: Float,
        expansion: Float,
        tint: Color,
        tuning: GlassTuning,
        lightDirection: Offset,
    ) {
        val lensScale = tuning.refraction / GlassTuning.Default.refraction
        val smoothExp = expansion * expansion * (3f - 2f * expansion)
        shader.setFloatUniform("padding", padding)
        shader.setFloatUniform("anchorRect", anchor.left, anchor.top, anchor.right, anchor.bottom)
        shader.setFloatUniform("anchorRadius", anchorRadius)
        shader.setFloatUniform("panelRect", panel.left, panel.top, panel.right, panel.bottom)
        shader.setFloatUniform("panelRadius", panelRadius)
        shader.setFloatUniform("fusionRadius", max(fusionRadius, 0f))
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

        val hasBridge = if (fusionRadius > 1f) (fusionRadius / (46f * density)).coerceIn(0f, 1f) else 0f
        shader.setFloatUniform("neckDispersion", 0.55f * hasBridge)
        shader.setFloatUniform("highlightWidth", Theme.GlassTuning.HighlightWidth.value * density)
        val scrollHighlight = Theme.GlassTuning.Highlight * (tuning.highlight * 2f)
        val panelHighlight = Theme.CatalogGlass.PlainHighlight * (tuning.highlight * 2f)
        shader.setFloatUniform("scrollHighlight", scrollHighlight)
        shader.setFloatUniform("panelHighlight", panelHighlight)
        shader.setFloatUniform("neckSheen", (if (Theme.isDark) 0.08f else 0.14f) * hasBridge)

        val satScale = tuning.saturation * 2f
        shader.setFloatUniform("scrollSaturation", Theme.NavGlass.Saturation * satScale)
        shader.setFloatUniform("panelSaturation", 1.5f * satScale)
        shader.setFloatUniform("panelBrightness", if (!Theme.isDark) 0.20f else 0f)
        shader.setFloatUniform("lightDirection", lightDirection.x, lightDirection.y)
        // tintAlpha 与 AmbientGlassSurface 保持严格一致（tuning.tintStrength），起止零跳色。
        shader.setFloatUniform("tintAlpha", tuning.tintStrength)
        shader.setColorUniform("tint", tint.toArgb())

        // 模糊半径从按钮（SCROLL）连续平滑插值到面板（OSHIN_PANEL），消除首帧模糊跳变。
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

/**
 * 与 NavigationGlassEffect 同源光学公式的液态玻璃 Metaball 融合着色器：
 * 通过 dA - dP 计算每个像素归属源按钮（SCROLL）还是展开面板（OSHIN_PANEL），
 * 在融合液桥上平滑渐变光学参数，消除从小到大展开与交接时的任何色彩断层。
 */
private const val LIQUID_MORPH_SHADER = """
uniform shader content;
uniform float padding;
uniform float4 anchorRect;
uniform float anchorRadius;
uniform float4 panelRect;
uniform float panelRadius;
uniform float fusionRadius;
uniform float expansion;
uniform float scrollLensHeight;
uniform float panelLensHeight;
uniform float scrollRefraction;
uniform float panelRefraction;
uniform float neckDispersion;
uniform float highlightWidth;
uniform float scrollHighlight;
uniform float panelHighlight;
uniform float neckSheen;
uniform float scrollSaturation;
uniform float panelSaturation;
uniform float panelBrightness;
uniform float2 lightDirection;
uniform float tintAlpha;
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
    float2 h = max((anchorRect.zw - anchorRect.xy) * 0.5, float2(0.5));
    float2 c = (anchorRect.xy + anchorRect.zw) * 0.5;
    float r = min(anchorRadius, min(h.x, h.y));
    return sdRoundedRect(p - c, h, r);
}

float sdPanel(float2 p) {
    float2 h = max((panelRect.zw - panelRect.xy) * 0.5, float2(0.5));
    float2 c = (panelRect.xy + panelRect.zw) * 0.5;
    float r = min(panelRadius, min(h.x, h.y));
    return sdRoundedRect(p - c, h, r);
}

float sdMorph(float2 p) {
    return smin(sdAnchor(p), sdPanel(p), fusionRadius);
}

float2 gradMorph(float2 p) {
    float eps = 1.5;
    float gx = sdMorph(p + float2(eps, 0.0)) - sdMorph(p - float2(eps, 0.0));
    float gy = sdMorph(p + float2(0.0, eps)) - sdMorph(p - float2(0.0, eps));
    float2 g = float2(gx, gy);
    return g / max(length(g), 0.0001);
}

half4 main(float2 coord) {
    float2 point = coord - padding;
    float dA = sdAnchor(point);
    float dP = sdPanel(point);
    float sd = smin(dA, dP, fusionRadius);
    float mask = 1.0 - smoothstep(-0.75, 0.75, sd);
    if (mask <= 0.0) return half4(0.0);

    // 逐像素归属权重：源按钮侧保持 0（SCROLL 按钮原色），面板侧随展开平滑升至 expansion（OSHIN_PANEL 目标色）。
    float blendBand = max(fusionRadius * 0.45, 16.0);
    float pixelPanelWeight = smoothstep(-blendBand, blendBand, dA - dP);
    float panelMix = pixelPanelWeight * expansion;

    float neckFactor = 0.0;
    if (fusionRadius > 1.0) {
        neckFactor = exp(-abs(dA - dP) / max(fusionRadius * 0.34, 1.0));
    }

    float2 grad = gradMorph(point);
    float lensH = mix(scrollLensHeight, panelLensHeight, panelMix);
    float lensAmt = mix(scrollRefraction, panelRefraction, panelMix);
    float2 disp = float2(0.0);
    if (lensH > 0.0 && lensAmt > 0.0 && -sd < lensH) {
        float t = clamp(1.0 - max(-sd, 0.0) / lensH, 0.0, 1.0);
        float arc = 1.0 - sqrt(max(1.0 - t * t, 0.0));
        disp = -arc * lensAmt * (1.0 + 0.22 * neckFactor) * grad;
    }

    float2 sampleCoord = coord + disp;
    half4 source;
    float dispScale = neckDispersion * neckFactor;
    if (dispScale > 0.001 && dot(disp, disp) > 0.04) {
        float2 split = disp * dispScale * 0.22;
        half r = content.eval(sampleCoord + split).r;
        half g = content.eval(sampleCoord).g;
        half b = content.eval(sampleCoord - split).b;
        source = half4(r, g, b, 1.0);
    } else {
        source = content.eval(sampleCoord);
    }

    half3 color = source.rgb;
    half luma = dot(color, half3(0.2126, 0.7152, 0.0722));
    float sat = mix(scrollSaturation, panelSaturation, panelMix);
    color = mix(half3(luma), color, half(sat));
    color += half3(half(panelBrightness * panelMix));
    color = mix(color, tint.rgb, half(tintAlpha));

    // 与 NavigationGlassEffect 完全一致的高光权重插值（SCROLL 环境方向高光 → OSHIN_PANEL 柔和包边高光）。
    float hw = max(highlightWidth, 0.5);
    if (-sd < hw * 1.6) {
        float edge = 1.0 - smoothstep(hw * 0.5, hw * 1.5, max(-sd, 0.0));
        float2 light = normalize(lightDirection);
        float dLight = dot(grad, light);
        float hl = mix(scrollHighlight, panelHighlight, panelMix);
        float ambientWeight = 1.0 - panelMix;
        float plainWeight = panelMix;
        if (ambientWeight > 0.0) {
            half3 ambient = mix(color, half3(half(step(0.0, dLight))), half(edge * abs(dLight) * hl));
            color = mix(color, ambient, half(ambientWeight));
        }
        color += half3(half(edge * plainWeight * hl));
        color += half3(half(edge * neckSheen * neckFactor));
    }

    color = clamp(color, half3(0.0), half3(1.0));
    half alpha = half(mask);
    return half4(color * alpha, alpha);
}
"""
