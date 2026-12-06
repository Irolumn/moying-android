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
 * - API 33+：使用 AGSL 多项式平滑并集（smin）在同一 GPU 纹理上合并源胶囊与展开面板的 SDF，
 *   让折射透镜、方向高光与微棱镜色散沿着拉伸出的凹面液柱完整包覆，随后平滑收细断丝。
 * - API 26–32：使用凹面贝塞尔液桥 Path 降级绘制半透磨砂融桥，保留一致的视觉过渡。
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
                    // 读取实时动画进度，确保即便合并包围盒尺寸未变也会逐帧触发绘制更新。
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
                    val canSample = morphEffect != null && backdrop != null && backdrop.ready &&
                        sameHierarchy && !hostBounds.isEmpty

                    if (canSample && morphEffect != null && backdrop != null) {
                        val lightDir = if (tuning.highlight > 0f) light.value
                        else Offset(Theme.NavGlass.LightX, Theme.NavGlass.LightY)
                        morphEffect.update(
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
                        if (glassLayer.renderEffect !== morphEffect.effect) {
                            glassLayer.renderEffect = morphEffect.effect
                        }
                        val origin = if (sourceCoords != null && targetCoords != null) {
                            targetCoords.localPositionOf(sourceCoords, Offset.Zero)
                        } else {
                            Offset(backdrop.bounds.left - hostBounds.left, backdrop.bounds.top - hostBounds.top)
                        }
                        val endX = if (sourceCoords != null && targetCoords != null) {
                            targetCoords.localPositionOf(sourceCoords, Offset(sourceCoords.size.width.toFloat(), 0f))
                        } else {
                            origin + Offset(backdrop.bounds.width, 0f)
                        }
                        val endY = if (sourceCoords != null && targetCoords != null) {
                            targetCoords.localPositionOf(sourceCoords, Offset(0f, sourceCoords.size.height.toFloat()))
                        } else {
                            origin + Offset(0f, backdrop.bounds.height)
                        }
                        val sx = (endX.x - origin.x) / (sourceCoords?.size?.width?.toFloat() ?: backdrop.bounds.width).coerceAtLeast(1f)
                        val sy = (endY.y - origin.y) / (sourceCoords?.size?.height?.toFloat() ?: backdrop.bounds.height).coerceAtLeast(1f)
                        glassLayer.record(size = dimensions) {
                            clipRect(0f, 0f, dimensions.width.toFloat(), dimensions.height.toFloat()) {
                                translate(padding + origin.x, padding + origin.y) {
                                    scale(sx, sy, pivot = Offset.Zero) { drawLayer(backdrop.layer) }
                                }
                            }
                        }
                        translate(-padding, -padding) { drawLayer(glassLayer) }
                    } else {
                        // 旧版系统或背景未就绪时的平滑半透融桥降级，确保粘连拉丝同样清晰可见。
                        val fillAlpha = (tuning.translucentOpacity + 0.24f).coerceIn(0.42f, 0.86f)
                        val fill = surfaceTint.copy(alpha = fillAlpha)
                        val rim = Brush.verticalGradient(listOf(Theme.Glass.RimLight, Theme.Glass.RimQuiet, Theme.Glass.RimBottom))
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
        shader.setFloatUniform("padding", padding)
        shader.setFloatUniform("anchorRect", anchor.left, anchor.top, anchor.right, anchor.bottom)
        shader.setFloatUniform("anchorRadius", anchorRadius)
        shader.setFloatUniform("panelRect", panel.left, panel.top, panel.right, panel.bottom)
        shader.setFloatUniform("panelRadius", panelRadius)
        shader.setFloatUniform("fusionRadius", max(fusionRadius, 0f))
        val refractionHeight = (14f + 10f * expansion) * density
        val refractionAmount = (26f + 16f * expansion) * density * lensScale
        shader.setFloatUniform("refractionHeight", refractionHeight)
        shader.setFloatUniform("refractionAmount", refractionAmount)
        val hasBridge = if (fusionRadius > 1f) (fusionRadius / (42f * density)).coerceIn(0f, 1f) else 0f
        shader.setFloatUniform("dispersion", (0.25f + 0.65f * hasBridge).coerceIn(0f, 0.90f))
        shader.setFloatUniform("highlightWidth", 1.35f * density)
        val baseHighlight = Theme.CatalogGlass.PlainHighlight * (tuning.highlight * 2f)
        shader.setFloatUniform("highlight", (baseHighlight + 0.22f * hasBridge).coerceIn(0f, 0.95f))
        shader.setFloatUniform("neckSheen", (if (Theme.isDark) 0.16f else 0.24f) * hasBridge)
        shader.setFloatUniform("saturation", 1.45f * (tuning.saturation * 2f))
        shader.setFloatUniform("brightness", if (!Theme.isDark) 0.14f * expansion else 0.04f * hasBridge)
        shader.setFloatUniform("lightDirection", lightDirection.x, lightDirection.y)
        val tintAlpha = max(tuning.tintStrength, if (Theme.isDark) 0.36f else 0.44f).coerceIn(0.24f, 0.78f)
        shader.setFloatUniform("tintAlpha", tintAlpha)
        shader.setColorUniform("tint", tint.toArgb())

        val blurRadiusDp = catalogBlurRadius(CatalogGlassStyle.OSHIN_PANEL, 0f, tuning, expansion)
        val blurPx = blurRadiusDp * density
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
 * 真实液态玻璃 Metaball 融合着色器：
 * 通过多项式平滑最小值 smin(dAnchor, dPanel, fusionRadius) 生成曲面凹颈液桥，
 * 并用中心差分法线驱动整条粘连轮廓的圆弧透镜折射、三通道色散与边缘高光。
 */
private const val LIQUID_MORPH_SHADER = """
uniform shader content;
uniform float padding;
uniform float4 anchorRect;
uniform float anchorRadius;
uniform float4 panelRect;
uniform float panelRadius;
uniform float fusionRadius;
uniform float refractionHeight;
uniform float refractionAmount;
uniform float dispersion;
uniform float highlightWidth;
uniform float highlight;
uniform float neckSheen;
uniform float saturation;
uniform float brightness;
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
    float mask = 1.0 - smoothstep(-0.85, 0.85, sd);
    if (mask <= 0.0) return half4(0.0);

    float2 grad = gradMorph(point);
    float neckFactor = 0.0;
    if (fusionRadius > 1.0) {
        neckFactor = exp(-abs(dA - dP) / max(fusionRadius * 0.34, 1.0));
    }

    float2 disp = float2(0.0);
    if (refractionHeight > 0.0 && refractionAmount > 0.0 && -sd < refractionHeight) {
        float t = clamp(1.0 - max(-sd, 0.0) / refractionHeight, 0.0, 1.0);
        float arc = 1.0 - sqrt(max(1.0 - t * t, 0.0));
        disp = -arc * refractionAmount * (1.0 + 0.35 * neckFactor) * grad;
    }

    float2 sampleCoord = coord + disp;
    half4 source;
    float dispScale = dispersion * (0.65 + 0.65 * neckFactor);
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
    color = mix(half3(luma), color, half(saturation));
    color += half3(half(brightness));
    color = mix(color, tint.rgb, half(tintAlpha * (1.0 - 0.16 * neckFactor)));

    float hw = max(highlightWidth, 0.75);
    if (-sd < hw * 2.6) {
        float edge = 1.0 - smoothstep(hw * 0.35, hw * 2.6, max(-sd, 0.0));
        float2 light = normalize(lightDirection);
        float dLight = dot(grad, light);
        float directional = edge * abs(dLight);
        color = mix(color, half3(half(step(0.0, dLight))), half(directional * highlight));
        color += half3(half(edge * (0.08 + neckSheen * (0.45 + 0.85 * neckFactor))));
    }

    color = clamp(color, half3(0.0), half3(1.0));
    half alpha = half(mask);
    return half4(color * alpha, alpha);
}
"""
