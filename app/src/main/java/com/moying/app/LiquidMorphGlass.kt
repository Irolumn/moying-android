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

/** 同帧由 CapsulePanelHost 的 Layout 写入、由 LiquidMorphGlassSurface 的 Draw 阶段零重组读取的三体几何快照。 */
@Stable
internal class LiquidMorphGeometry(val buttonRow: Boolean = false) {
    var anchorLocal: Rect = Rect.Zero
    var anchorRadiusPx: Float = 0f
    var panelLocal: Rect = Rect.Zero
    var panelRadiusPx: Float = 0f
    // Optional third capsule in a row. A zero-width rectangle disables its contribution.
    var thirdLocal: Rect = Rect.Zero
    var thirdFilletPx: Float = 0f
    var bridgePointA: Offset = Offset.Zero
    var bridgePointP: Offset = Offset.Zero
    var neckEndA: Float = 0f
    var neckEndP: Float = 0f
    var neckWaist: Float = 0f
    var bridgeActive: Boolean = false
    var anchorFilletPx: Float = 0f
    var panelFilletPx: Float = 0f
    var overlapFilletPx: Float = 0f
    var neckVisualStrength: Float = 0f
    var expansion: Float = 0f
    var active: Boolean = false
}

// Scrolling a stationary row changes the backdrop origin, but not its optical filter.
private data class ButtonRowOptics(
    val first: Rect, val second: Rect, val third: Rect,
    val leftJoin: Float, val rightJoin: Float,
    val light: Offset, val tint: Color, val tuning: GlassTuning, val dark: Boolean,
)

/**
 * 按钮 ↔ 面板「悬链面细颈液桥」液态玻璃渲染层：
 * 保持源按钮与展开面板各自轮廓规整，通过对称悬链面液桥与局部小润湿倒角连接并自然收细断丝，
 * 光学与 NavigationGlassEffect 的 SCROLL / OSHIN_PANEL 及 3D 连续光效严格对齐。
 */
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
                        // API < 33 降级：透明度与 AmbientGlassSurface 一致，仅在液桥未断丝时绘制对称凹面路径。
                        val fill = surfaceTint.copy(alpha = tuning.translucentOpacity)
                        val rim = Brush.verticalGradient(listOf(Theme.NavGlass.TopRim, Theme.NavGlass.QuietRim, Theme.NavGlass.BottomRim))
                        val stroke = Theme.NavGlass.OuterStroke.toPx()
                        if (geometry.bridgeActive && geometry.neckWaist > 1f) {
                            buildFallbackBridgePath(fallbackPath, geometry)
                            drawPath(fallbackPath, fill)
                            drawPath(fallbackPath, rim, style = Stroke(stroke))
                        }
                        fun drawCapsule(rect: Rect, radius: Float) {
                            if (rect.isEmpty) return
                            drawRoundRect(fill, rect.topLeft, rect.size, CornerRadius(radius))
                            drawRoundRect(rim, rect.topLeft, rect.size, CornerRadius(radius), style = Stroke(stroke))
                        }
                        drawCapsule(curAnchor, curAnchorRadius)
                        drawCapsule(curPanel, curPanelRadius)
                        drawCapsule(geometry.thirdLocal, geometry.thirdLocal.height * .5f)
                    }
                }
            },
    )
}

/** 构造对称凹面贝塞尔液桥轮廓，供 API < 33 降级渲染。 */
private fun buildFallbackBridgePath(path: Path, geometry: LiquidMorphGeometry) {
    path.reset()
    val pA = geometry.bridgePointA
    val pP = geometry.bridgePointP
    val rA = geometry.neckEndA.coerceAtLeast(2f)
    val rP = geometry.neckEndP.coerceAtLeast(2f)
    val rW = geometry.neckWaist.coerceIn(1f, min(rA, rP))
    val midX = (pA.x + pP.x) * 0.5f
    val midY = (pA.y + pP.y) * 0.5f
    path.moveTo(pA.x - rA, pA.y)
    path.quadraticTo(midX - rW, midY, pP.x - rP, pP.y)
    path.lineTo(pP.x + rP, pP.y)
    path.quadraticTo(midX + rW, midY, pA.x + rA, pA.y)
    path.close()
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
        shader.setFloatUniform(
            "bridgePoints",
            geometry.bridgePointA.x,
            geometry.bridgePointA.y,
            geometry.bridgePointP.x,
            geometry.bridgePointP.y,
        )
        shader.setFloatUniform(
            "bridgeProfile",
            max(geometry.neckEndA, 0.5f),
            max(geometry.neckEndP, 0.5f),
            geometry.neckWaist,
            if (geometry.bridgeActive) 1f else 0f,
        )
        shader.setFloatUniform(
            "bridgeFillets",
            max(geometry.anchorFilletPx, 0f),
            max(geometry.panelFilletPx, 0f),
            max(geometry.overlapFilletPx, 0f),
            geometry.neckVisualStrength.coerceIn(0f, 1f),
        )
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

        val bridgeStrength = geometry.neckVisualStrength.coerceIn(0f, 1f)
        shader.setFloatUniform("neckDispersion", 0.42f * bridgeStrength)
        shader.setFloatUniform("highlightWidth", Theme.GlassTuning.HighlightWidth.value * density)
        val scrollHighlight = Theme.GlassTuning.Highlight * (tuning.highlight * 2f)
        val panelHighlight = Theme.CatalogGlass.PlainHighlight * (tuning.highlight * 2f)
        shader.setFloatUniform("scrollHighlight", scrollHighlight)
        shader.setFloatUniform("panelHighlight", panelHighlight)
        shader.setFloatUniform("neckSheen", (if (Theme.isDark) 0.03f else 0.06f) * bridgeStrength)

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

/**
 * 三体悬链面液桥着色器：
 * 1) 源按钮与面板保持规整圆角矩形轮廓；
 * 2) 液桥采用三次 Hermite 垂直切入中心线 + 悬链面 cosh(1.6s) 沙漏剖面 + 局部梯度长度校正；
 * 3) 腰径平滑过零转负自动形成双尖端对称断丝回缩，配合局部小润湿倒角（4–7dp），无大包块与裁平穿帮。
 */
private const val LIQUID_MORPH_SHADER = """
uniform shader content;
uniform float padding;
uniform float4 anchorRect;
uniform float anchorRadius;
uniform float4 panelRect;
uniform float panelRadius;
uniform float4 thirdRect;
uniform float thirdFillet;
uniform float4 bridgePoints;
uniform float4 bridgeProfile;
uniform float4 bridgeFillets;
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

float sdNeck(float2 p) {
    float2 pA = bridgePoints.xy;
    float2 pP = bridgePoints.zw;
    float spanY = pP.y - pA.y;
    if (abs(spanY) < 1.0) return 1e5;
    float u = clamp((p.y - pA.y) / spanY, 0.0, 1.0);
    // 三次 Hermite S 曲线中心线，在按钮与面板两端均垂直切入（导数为 0）。
    float h = u * u * (3.0 - 2.0 * u);
    float cx = mix(pA.x, pP.x, h);
    float dcx_dy = ((pP.x - pA.x) * 6.0 * u * (1.0 - u)) / spanY;
    // 悬链面剖面：(cosh(1.6 * s) - 1) / (cosh(1.6) - 1)，s=0 在腰部（导数为 0，左右无缝 C1 衔接）。
    float s = abs(2.0 * u - 1.0);
    float ePos = exp(1.6 * s);
    float eNeg = exp(-1.6 * s);
    float coshNorm = (0.5 * (ePos + eNeg) - 1.0) / 1.5774645;
    float sinhNorm = (0.5 * (ePos - eNeg) * 1.6) / 1.5774645;
    float rEnd = u < 0.5 ? bridgeProfile.x : bridgeProfile.y;
    float rWaist = bridgeProfile.z;
    float rHalf = rWaist + (rEnd - rWaist) * coshNorm;
    float ds_du = u < 0.5 ? -2.0 : 2.0;
    float dr_dy = ((rEnd - rWaist) * sinhNorm * ds_du) / spanY;
    float dx = p.x - cx;
    float side = dx >= 0.0 ? 1.0 : -1.0;
    float slope = dcx_dy + side * dr_dy;
    float latDist = (abs(dx) - rHalf) / sqrt(1.0 + slope * slope);
    float yMin = min(pA.y, pP.y);
    float yMax = max(pA.y, pP.y);
    float midY = 0.5 * (yMin + yMax);
    float halfSpanY = 0.5 * (yMax - yMin);
    float dY = abs(p.y - midY) - halfSpanY;
    return length(max(float2(latDist, dY), 0.0)) + min(max(latDist, dY), 0.0);
}

float sdMorph(float2 p) {
    float dA = sdAnchor(p);
    float dP = sdPanel(p);
    if (bridgeProfile.w > 0.5) {
        float dN = sdNeck(p);
        float dAB = smin(dA, dN, bridgeFillets.x);
        float dAll = smin(dAB, dP, bridgeFillets.y);
        return bridgeFillets.z > 0.1 ? smin(dAll, smin(dA, dP, bridgeFillets.z), 1.5) : dAll;
    }
    float pairDist = smin(dA, dP, bridgeFillets.z);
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
    float dA = sdAnchor(point);
    float dP = sdPanel(point);
    float dN = bridgeProfile.w > 0.5 ? sdNeck(point) : 1e5;
    float sd = sdMorph(point);
    float mask = 1.0 - smoothstep(-0.75, 0.75, sd);
    if (mask <= 0.0) return half4(0.0);

    // 逐像素归属权重：源按钮保持 SCROLL 原色，面板侧平滑升至 OSHIN_PANEL，液桥区自然线性过渡。
    float blendBand = max(max(bridgeFillets.x, bridgeFillets.y) * 2.2, 16.0);
    float pixelPanelWeight = smoothstep(-blendBand, blendBand, dA - dP);
    float panelMix = pixelPanelWeight * expansion;

    float neckFactor = 0.0;
    if (bridgeProfile.w > 0.5 && bridgeFillets.w > 0.001) {
        float nearNeck = 1.0 - smoothstep(0.0, max(bridgeFillets.y * 2.5, 10.0), max(dN, 0.0));
        float awayFromBodies = smoothstep(-2.0, 6.0, min(dA, dP));
        neckFactor = nearNeck * awayFromBodies * bridgeFillets.w;
    }

    float2 grad = gradMorph(point);
    float lensH = mix(scrollLensHeight, panelLensHeight, panelMix);
    float lensAmt = mix(scrollRefraction, panelRefraction, panelMix);
    float2 disp = float2(0.0);
    if (lensH > 0.0 && lensAmt > 0.0 && -sd < lensH) {
        float t = clamp(1.0 - max(-sd, 0.0) / lensH, 0.0, 1.0);
        float arc = 1.0 - sqrt(max(1.0 - t * t, 0.0));
        disp = -arc * lensAmt * (1.0 + 0.16 * neckFactor) * grad;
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
        color += half3(half(edge * neckSheen * neckFactor));
    }

    color = clamp(color, half3(0.0), half3(1.0));
    half alpha = half(mask);
    return half4(color * alpha, alpha);
}
"""
