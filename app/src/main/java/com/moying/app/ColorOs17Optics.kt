/*
 * ColorOS 17 COUI-inspired AGSL optics, progressive edge fade, conic track glow
 * and grid spring-chain motion adapted for Moying Studio (Jetpack Compose).
 *
 * Pure Kotlin + Compose + Android 13+ RuntimeShader (with graceful API 26-32 fallbacks).
 * Zero system-signature or OEM private API dependencies.
 */
package com.moying.app

import android.graphics.RuntimeShader
import android.os.Build
import android.os.SystemClock
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow

// region Shared ColorOS 17 G2 Curvature + Noise/Dither AGSL Library

/**
 * ColorOS 17 G2 连续曲率 SDF 与防色带工具库：
 * - 普通圆角采用平滑交集超椭圆（与 Compose RoundedCornerShape 裁剪边界 100% 贴合不溢出，同时消除直边→圆弧的曲率折断）；
 * - 胶囊形状（r >= min(halfSize)）接入平滑接缝胶囊 SDF（smoothMaxSqrt），让端点高光与折射自然过渡；
 * - 内置 ColorOS 17 柔光微噪点（softLight + noise）与双哈希三角分布抖动（dither），彻底消除 8-bit 渐变色带。
 */
internal const val COLOROS_G2_MATH_AGSL = """
const float CO_EPS = 1e-5;

float coNoise(float2 p) {
    return fract(sin(dot(p.yx, float2(79.1214, 78.233))) * 43760.5453);
}

float coSoftLight(float a, float b) {
    float l = b - (1.0 - 2.0 * a) * b * (1.0 - b);
    float h = b + (2.0 * a - 1.0) * (sqrt(max(b, 0.0)) - b);
    return mix(l, h, step(0.5, a));
}

float coDither(float2 coord, float strength) {
    float n1 = fract(sin(dot(coord, float2(12.9898, 78.233))) * 43758.5453);
    float n2 = fract(sin(dot(coord + float2(1.0, 1.0), float2(12.9898, 78.233))) * 43758.5453);
    return (n1 + n2 - 1.0) * strength / 255.0;
}

float coRadiusAt(float2 coord, float4 radii) {
    float2 s = step(float2(0.0), coord);
    float rTop = mix(radii.x, radii.y, s.x);
    float rBot = mix(radii.w, radii.z, s.x);
    return mix(rTop, rBot, s.y);
}

float coSdBoxCorner(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
}

float coSmoothMaxSqrt(float a, float b, float k) {
    float d = a - b;
    return 0.5 * (a + b + sqrt(d * d + k * k));
}

// ColorOS 17 NEW_G2 平滑胶囊 SDF：在直线与半圆切点引入温和的 smoothMaxSqrt 过渡，消除垂直高光折痕。
float coSdSmoothCapsule(float2 pLocal, float2 halfSize) {
    bool isVertical = halfSize.x < halfSize.y;
    float2 hs = isVertical ? halfSize.yx : halfSize;
    float2 pl = isVertical ? pLocal.yx : pLocal;
    float2 q = float2(sqrt(pl.x * pl.x + 1.0), sqrt(pl.y * pl.y + 1.0));
    float r = max(hs.y, 1.0);
    float a = max(hs.x - r, 0.0);
    float scale = r * 0.0125;
    float kMaxEff = 18.0 * scale;
    float xBandEff = max(54.0 * scale, 2.0);
    float yBandEff = max(48.0 * scale, 2.0);
    float s = q.x - a;
    float xHard = max(s, 0.0);
    float xSoft = kMaxEff > 0.0 ? coSmoothMaxSqrt(s, 0.0, kMaxEff) : xHard;
    float wx = 1.0 - smoothstep(0.0, xBandEff, abs(s));
    float wy = smoothstep(r - yBandEff, r, q.y);
    float x = mix(xHard, xSoft, clamp(wx * wy, 0.0, 1.0));
    return length(float2(x, q.y)) - r;
}

// G2 连续曲率圆角矩形 SDF：
// - 普通圆角卡片严格保持与 Compose RoundedCornerShape 零偏置贴合（杜绝 OSHIN_POSTER 四角折射漏底色）；
// - 胶囊形状（r 接近短边一半且非正圆）平滑切入 ColorOS 17 NEW_G2 平滑接缝胶囊 SDF。
float coSdG2RoundedRect(float2 p, float2 halfSize, float radius) {
    float minDim = min(halfSize.x, halfSize.y);
    float r = clamp(radius, 0.0, minDim);
    float dArc = coSdBoxCorner(p, halfSize, r);
    if (r < 3.0) return dArc;
    float capsuleBlend = smoothstep(minDim * 0.88, minDim * 0.995, r) * step(1.08, max(halfSize.x, halfSize.y) / max(minDim, 1.0));
    if (capsuleBlend > 0.001) {
        float dCap = coSdSmoothCapsule(p, halfSize);
        return mix(dArc, max(dArc, dCap), capsuleBlend);
    }
    return dArc;
}

// 无分支 C∞ 连续 G2 解析法线：
// 用 ColorOS 17 同源 smoothMaxSqrt 柔化直边到圆弧的切点跳变，确保高光与折射沿 G2 曲线丝滑过渡，
// 且在任意圆角内侧与 45° 对角线处严格向外、零折点、零畸变。
float2 coGradSdG2RoundedRect(float2 p, float2 halfSize, float radius) {
    float minDim = min(halfSize.x, halfSize.y);
    float r = clamp(radius, 0.0, minDim);
    float2 q = abs(p) - (halfSize - float2(r));
    float k = clamp(r * 0.22, 1.25, 9.0);
    float2 softOut = float2(coSmoothMaxSqrt(q.x, 0.0, k), coSmoothMaxSqrt(q.y, 0.0, k));
    float2 dir = p / sqrt(p * p + float2(4.0));
    float2 g = dir * softOut;
    float len = length(g);
    return len > CO_EPS ? (g / len) : float2(0.0, -1.0);
}
"""

// endregion

// region 1 & 2. Single-Pass ColorOS 17 ShadowEdge Inner Shadow Shader

/**
 * 移植自 ColorOS 17 `ShadowEdge.smali` + `InnerShadowStylePresets.smali`：
 * 单 Pass 完成 G2 连续曲率双段内阴影（偏移体量内影 uFadeIn + 边缘微厚内晕 uFadeOut）+ softLight 微噪点防色带，
 * 替代原有的每卡独立 Offscreen GraphicsLayer + BlurEffect，显存带宽更低且浅/深色零色带。
 */
internal const val COLOROS_SHADOW_EDGE_INNER_SHADER = """
uniform float2 u_size;
uniform float4 u_cornerRadii;
uniform float4 u_shadowColorAndAlpha;   // rgb (0..1), baseAlpha
uniform float4 u_fadeParams;            // fadeInPx, fadeOutPx, offsetX, offsetY
uniform float4 u_curveParams;           // fadeInPow, fadeInMix, outerRimRatio, ditherStrength

$COLOROS_G2_MATH_AGSL

half4 main(float2 fragCoord) {
    float2 halfSize = u_size * 0.5;
    float2 pos = fragCoord - halfSize;
    float r = min(coRadiusAt(pos, u_cornerRadii), min(halfSize.x, halfSize.y));
    float d = coSdG2RoundedRect(pos, halfSize, r);
    // 严格裁剪在形状内部，边缘 1px 平滑抗锯齿
    float shape = 1.0 - smoothstep(-0.75, 0.5, d);
    if (shape <= 0.001) return half4(0.0);

    float fadeInPx = max(u_fadeParams.x, 1.0);
    float fadeOutPx = max(u_fadeParams.y, 1.0);
    float2 offset = u_fadeParams.zw;
    float baseAlpha = u_shadowColorAndAlpha.w;

    // 1. 偏移内阴影（模拟玻璃/卡片上沿向内压入的物理厚度感，过零点平滑过渡杜绝生硬阶梯）
    float2 shiftedPos = pos - offset;
    float rShift = min(coRadiusAt(shiftedPos, u_cornerRadii), min(halfSize.x, halfSize.y));
    float dShift = coSdG2RoundedRect(shiftedPos, halfSize, rShift);
    float inAlpha = smoothstep(-fadeInPx, fadeInPx * 0.28, dShift);
    float pMix = u_curveParams.y;
    if (pMix > 0.001) {
        float shaped = exp2(log2(max(inAlpha, CO_EPS)) * max(u_curveParams.x, 0.5));
        inAlpha = mix(inAlpha, shaped, pMix);
    }
    inAlpha *= baseAlpha;

    // 2. 周界柔和内晕（微弱勾勒浅色纯底上的容器轮廓，绝不发脏发灰）
    float rimAlpha = smoothstep(-fadeOutPx, 0.0, d);
    rimAlpha = rimAlpha * rimAlpha * baseAlpha * u_curveParams.z;
    float fadeAlpha = clamp(1.0 - (1.0 - inAlpha) * (1.0 - rimAlpha), 0.0, 1.0);

    // 3. ColorOS 17 柔光微噪点 + 抖动防 8-bit 色带
    float n = clamp((coNoise(fragCoord * 0.013) - 0.5) * 0.012 + 0.5, 0.0, 1.0);
    fadeAlpha = clamp(coSoftLight(n, fadeAlpha) + coDither(fragCoord, u_curveParams.w), 0.0, 1.0);

    float a = fadeAlpha * shape;
    float3 rgb = u_shadowColorAndAlpha.rgb * a;
    return half4(half3(rgb), half(a));
}
"""

// endregion

// region 3. ColorOS 17 3D Diffuse + Dithered Touch Spotlight Shader

/**
 * 移植自 ColorOS 17 `SpotLightShader.smali`：
 * - 3D 虚拟点光源高度漫反射（dot(N, normalize(vec3(delta, lightH)))）替代平面线性圆斑；
 * - 无分支（step/mix）防 GPU warp divergence；
 * - 双哈希三角分布抖动 + softLight 微噪点，深色 OLED 上完全零色带。
 */
internal const val COLOROS_TOUCH_SPOTLIGHT_SHADER = """
uniform float4 u_lightPosRadiusIntensity; // lightX, lightY, radius, intensity
uniform float4 u_lightColorAmbient;       // r, g, b, ambientStrength
uniform float4 u_lightingParams;          // diffuseStrength, lightHeight, noiseExp, ditherN

$COLOROS_G2_MATH_AGSL

half4 main(float2 fragCoord) {
    float2 lightP = u_lightPosRadiusIntensity.xy;
    float radius = max(u_lightPosRadiusIntensity.z, 1.0);
    float intensity = u_lightPosRadiusIntensity.w;

    float2 delta = fragCoord - lightP;
    float planarDist = length(delta);
    if (planarDist >= radius || intensity <= 0.001) {
        return half4(0.0);
    }

    float lightH = max(u_lightingParams.y, 1.0);
    float3 L = normalize(float3(delta, lightH));
    float diff = max(L.z, 0.0); // N = (0, 0, 1)
    float3 lightCol = u_lightColorAmbient.rgb;
    float ambientStr = u_lightColorAmbient.w;
    float diffuseStr = u_lightingParams.x;

    float att = smoothstep(1.0, 0.0, planarDist / radius);
    // 二次微收尾让光斑外圈自然融进背景，杜绝圆形边界硬圈
    att *= att * (1.35 - 0.35 * att);

    float3 lighting = (ambientStr + diffuseStr * diff) * lightCol * (att * 1.45 * intensity);
    float alpha = clamp(dot(lighting, float3(0.299, 0.587, 0.114)), 0.0, 1.0);

    // 柔光微噪点 + 双哈希三角抖动（仅在可见光晕内启用，外缘自然衰减归零，彻底消除色带与圆形边界硬圈）
    float noiseExp = u_lightingParams.z;
    float ditherN = u_lightingParams.w;
    float mask = max(max(lighting.r, lighting.g), lighting.b);
    float ditherGate = smoothstep(0.0, 0.035, mask);
    float n = clamp((coNoise(fragCoord * 9.259e-4) - 0.5) * noiseExp + 0.5, 0.0, 1.0);
    float softMask = clamp(coSoftLight(n, mask), 0.0, 1.0);
    lighting += float3(abs(softMask - mask)) * step(0.001, noiseExp) * ditherGate;

    float d = coDither(fragCoord, ditherN) * ditherGate;
    float dOn = step(0.001, ditherN);
    lighting = clamp(lighting + float3(d) * dOn, 0.0, 1.0);
    alpha = mix(alpha, clamp(alpha + d, 0.0, 1.0), dOn);
    alpha = clamp(max(alpha, max(max(lighting.r, lighting.g), lighting.b)), 0.0, 1.0);

    return half4(half3(lighting), half(alpha));
}
"""

// endregion

// region 4. ColorOS 17 Progressive Edge Fade (AppBarBlurParams Curve)

/**
 * ColorOS 17 `AppBarBlurParams` 三段非线性渐进雾面曲线（pos=[0, 0.4, 1.0], alpha=[0, 0.7, 1.0]）：
 * - 输入归一化位置 t in [0, 1]（0 = 透明内容侧，1 = 边缘锚定侧）；
 * - 输出经平滑加速曲线调制后的不透明度权重 [0, 1]，确保文字与海报在接近顶栏/底栏时自然隐入而非生硬截断。
 */
internal fun evaluateProgressiveEdgeWeight(
    fraction: Float,
    midPos: Float = 0.40f,
    midAlpha: Float = 0.70f,
    speed: Float = 1.15f,
): Float {
    val t = fraction.coerceIn(0f, 1f)
    if (t <= 0f) return 0f
    if (t >= 1f) return 1f
    val clampedMidPos = midPos.coerceIn(0.05f, 0.95f)
    val clampedMidAlpha = midAlpha.coerceIn(0f, 1f)
    val raw = if (t <= clampedMidPos) {
        val u = t / clampedMidPos
        val smooth = u * u * (3f - 2f * u)
        clampedMidAlpha * smooth
    } else {
        val u = (t - clampedMidPos) / (1f - clampedMidPos)
        val smooth = u * u * (3f - 2f * u)
        clampedMidAlpha + (1f - clampedMidAlpha) * smooth
    }
    return raw.pow(1f / speed.coerceIn(0.5f, 3f)).coerceIn(0f, 1f)
}

/** 根据滚动位移计算顶部渐进雾面激活度（顶部静止时为 0，滚动 64dp 后平滑满载至 1）。 */
internal fun resolveTopEdgeScrimProgress(
    firstVisibleIndex: Int,
    firstVisibleOffsetPx: Int,
    rampDistancePx: Float,
): Float {
    if (firstVisibleIndex > 0) return 1f
    if (rampDistancePx <= 0f) return if (firstVisibleOffsetPx > 0) 1f else 0f
    val t = (firstVisibleOffsetPx.coerceAtLeast(0).toFloat() / rampDistancePx).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** 构建 ColorOS 17 风格 6 停靠点非线性渐进垂直渐变（避免 3 点线性折痕）。 */
internal fun buildProgressiveEdgeBrush(
    baseColor: Color,
    maxAlpha: Float,
    fromTopToBottom: Boolean,
    midPos: Float = 0.40f,
    midAlpha: Float = 0.70f,
): Brush {
    val clampedMax = maxAlpha.coerceIn(0f, 1f)
    val stops = floatArrayOf(0f, 0.18f, 0.38f, 0.62f, 0.84f, 1f)
    val pairs = Array(stops.size) { idx ->
        val pos = stops[idx]
        val edgeFraction = if (fromTopToBottom) 1f - pos else pos
        val alpha = evaluateProgressiveEdgeWeight(edgeFraction, midPos = midPos, midAlpha = midAlpha) * clampedMax
        pos to baseColor.copy(alpha = alpha)
    }
    return Brush.verticalGradient(*pairs)
}

/**
 * ColorOS 17 顶部渐进边缘雾面（随列表滚动平滑淡入）：
 * 静止在页首时完全透明，内容上滑至顶栏/折叠悬浮栏下方时柔和隐入，消除海报在边缘处硬切。
 * 注意：首页与片库页面自身已含 statusBarsPadding，因此高度仅覆盖页面顶部渐隐区即可。
 */
@Composable
internal fun TopProgressiveEdgeScrim(
    intensity: Float,
    modifier: Modifier = Modifier,
    scrimHeight: Dp = 68.dp,
    maxAlphaOverride: Float? = null,
) {
    val alpha = intensity.coerceIn(0f, 1f)
    if (alpha <= 0.01f) return
    val dark = Theme.isDark
    val base = Theme.Colors.Background
    val peakBase = maxAlphaOverride ?: if (dark) 0.72f else 0.78f
    val peakAlpha = (peakBase * alpha).coerceIn(0f, 0.96f)
    val brush = remember(base, peakAlpha) {
        buildProgressiveEdgeBrush(
            baseColor = base,
            maxAlpha = peakAlpha,
            fromTopToBottom = true,
            midPos = 0.42f,
            midAlpha = 0.68f,
        )
    }
    Box(
        modifier
            .height(scrimHeight)
            .background(brush),
    )
}

// endregion

// region 5A. ColorOS 17 ConicLight Dual-Beam SeekBar Shader

/**
 * 移植自 ColorOS 17 `ConicLightShaderParams.smali` + `ConicLightPaintHost.smali`：
 * 从播放进度点向已播轨投射双层叠加圆锥光束（内芯高亮窄锥 + 外层柔和宽锥），
 * 具有指数径向与轴向衰减、RTL 自适应及防除零保护，适用于 LiquidSlider 液态玻璃模式与暗场/影院主题。
 */
internal const val COLOROS_CONIC_LIGHT_SHADER = """
uniform float2 u_resolution;
uniform float3 u_startColor;           // 0..1 RGB
uniform float3 u_endColor;             // 0..1 RGB
uniform float4 u_progressHeightParams; // process(0..1), rectWidth, height(0.1..1.0), heightFalloff
uniform float4 u_alphaParams;          // alpha1, alpha2, w0, spotRadius
uniform float4 u_coneParams;           // coneK1, coneK2, axialFalloff, radialFalloff
uniform float4 u_miscParams;           // globalAlpha, isRtl(0/1), trackY, halfTrackHeight

float4 coConicBloom(float2 q, float coneK, float coneAlpha) {
    float u_height = max(u_progressHeightParams.z, 0.05);
    float u_heightFalloff = max(u_progressHeightParams.w, 0.4);
    float w0 = u_alphaParams.z;
    float feather = max(u_alphaParams.w, 16.0);
    float axialFalloff = u_coneParams.z;
    float radialFalloff = u_coneParams.w;
    float globalAlpha = u_miscParams.x;

    float xp = max(-q.x, 0.0);
    float w0Px = max(w0 * feather, u_miscParams.w * 0.85);
    float wCone = coneK * xp + w0Px;
    float w = mix(w0Px, wCone, step(0.0, xp));

    float absY = abs(q.y);
    float d = absY - w;
    float edgeMask = 1.0 - smoothstep(0.0, feather * 0.42, d);

    float rNorm = absY / (w + 1e-4);
    float radial = exp(-radialFalloff * rNorm * rNorm);

    float xpNorm = xp / feather;
    float axial = exp(-axialFalloff * xpNorm);

    float maxHeight = max(feather * u_height, 1.0);
    float heightFactor = clamp(xp / maxHeight, 0.0, 1.0);
    float heightAtt = max(1.0 - exp2(log2(max(heightFactor, 1e-5)) * u_heightFalloff), 0.0);
    float overDist = max(xp - maxHeight, 0.0) / feather;
    heightAtt *= exp(-overDist * 3.0);

    float intensity = edgeMask * radial * heightAtt * axial;
    // 在进度点前做极柔的启动过渡，避免垂直硬切
    intensity *= smoothstep(0.0, 0.025 * feather, xp);

    float3 glowColor = mix(u_startColor, u_endColor, heightFactor);
    float a = clamp(intensity * coneAlpha * globalAlpha, 0.0, 1.0);
    return float4(glowColor * a, a);
}

half4 main(float2 fragCoord) {
    float u_process = clamp(u_progressHeightParams.x, 0.0, 1.0);
    float u_rectWidth = max(u_progressHeightParams.y, 1.0);
    float isRtl = u_miscParams.y;
    float trackY = u_miscParams.z;

    float startX = (u_resolution.x - u_rectWidth) * 0.5;
    float spotX = startX + u_rectWidth * mix(u_process, 1.0 - u_process, isRtl);
    float2 q = float2(fragCoord.x - spotX, fragCoord.y - trackY);
    q.x *= 1.0 - 2.0 * isRtl;

    // 进度点之后截断（仅向已播方向投射光锥）
    if (q.x >= 0.0) return half4(0.0);

    float4 b1 = coConicBloom(q, u_coneParams.x, u_alphaParams.x);
    float4 b2 = coConicBloom(q, u_coneParams.y, u_alphaParams.y);

    float3 rgb = min(float3(1.0), b1.rgb + b2.rgb);
    float a = clamp(b1.a + b2.a * (1.0 - b1.a), 0.0, 1.0);
    // 保证 premultiplied alpha 合法 (rgb <= a)
    a = clamp(max(a, max(max(rgb.r, rgb.g), rgb.b)), 0.0, 1.0);
    return half4(half3(rgb), half(a));
}
"""

internal class ConicLightTrackPainter {
    private val runtimeShader: Any? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching { RuntimeShader(COLOROS_CONIC_LIGHT_SHADER) }.getOrNull()
    } else null

    fun draw(
        scope: DrawScope,
        fraction: Float,
        trackStart: Float,
        trackEnd: Float,
        trackY: Float,
        trackHeightPx: Float,
        accentColor: Color,
        pressProgress: Float,
        isLtr: Boolean,
        isDark: Boolean,
    ) {
        val clamped = fraction.coerceIn(0f, 1f)
        val rectWidth = (trackEnd - trackStart).coerceAtLeast(1f)
        if (clamped <= 0.015f || rectWidth <= 4f || scope.size.width <= 0f || scope.size.height <= 0f) return
        val p = pressProgress.coerceIn(0f, 1f)
        // 静息态克制柔光，拖动时随指尖压力自然绽放
        val globalAlpha = (if (isDark) 0.34f else 0.24f) + (if (isDark) 0.50f else 0.36f) * p
        val beamRadius = (rectWidth * 0.36f).coerceIn(56f * scope.density, 190f * scope.density)
        val verticalPad = (trackHeightPx * (2.6f + 1.4f * p)).coerceAtMost(scope.size.height * 0.5f)
        val clipTop = (trackY - verticalPad).coerceAtLeast(0f)
        val clipBottom = (trackY + verticalPad).coerceAtMost(scope.size.height)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && runtimeShader is RuntimeShader) {
            // 起色靠近播头偏亮白，尾色渐变为主题强调色，呈现光学高光纵深
            val startR = (accentColor.red * 0.45f + 0.55f).coerceIn(0f, 1f)
            val startG = (accentColor.green * 0.45f + 0.55f).coerceIn(0f, 1f)
            val startB = (accentColor.blue * 0.45f + 0.55f).coerceIn(0f, 1f)
            runtimeShader.setFloatUniform("u_resolution", scope.size.width, scope.size.height)
            runtimeShader.setFloatUniform("u_startColor", startR, startG, startB)
            runtimeShader.setFloatUniform("u_endColor", accentColor.red, accentColor.green, accentColor.blue)
            runtimeShader.setFloatUniform(
                "u_progressHeightParams",
                clamped,
                rectWidth,
                0.78f + 0.22f * p,
                1.35f,
            )
            runtimeShader.setFloatUniform(
                "u_alphaParams",
                0.88f,
                0.42f,
                0.012f,
                beamRadius,
            )
            runtimeShader.setFloatUniform(
                "u_coneParams",
                0.06f + 0.04f * p,
                0.18f + 0.10f * p,
                1.65f,
                1.55f,
            )
            runtimeShader.setFloatUniform(
                "u_miscParams",
                globalAlpha,
                if (isLtr) 0f else 1f,
                trackY,
                trackHeightPx * 0.5f,
            )
            val blend = if (isDark) BlendMode.Screen else BlendMode.SrcOver
            scope.clipRect(trackStart, clipTop, trackEnd, clipBottom) {
                drawRect(
                    brush = ShaderBrush(runtimeShader),
                    topLeft = Offset(trackStart, clipTop),
                    size = Size(rectWidth, (clipBottom - clipTop).coerceAtLeast(1f)),
                    blendMode = blend,
                )
            }
        } else {
            // API 26-32 轻量柔和光晕降级
            val headX = trackStart + rectWidth * if (isLtr) clamped else (1f - clamped)
            val glowRadius = (beamRadius * 0.55f).coerceAtLeast(24f)
            scope.clipRect(trackStart, clipTop, trackEnd, clipBottom) {
                drawCircle(
                    brush = Brush.radialGradient(
                        0f to accentColor.copy(alpha = globalAlpha * 0.55f),
                        0.55f to accentColor.copy(alpha = globalAlpha * 0.20f),
                        1f to Color.Transparent,
                        center = Offset(headX, trackY),
                        radius = glowRadius,
                    ),
                    radius = glowRadius,
                    center = Offset(headX, trackY),
                    blendMode = if (isDark) BlendMode.Screen else BlendMode.SrcOver,
                )
            }
        }
    }
}

// endregion

// region 5B. ColorOS 17 Grid Spring Chain (COUIGridSpringChain Micro-Elastic Cascade)

/**
 * 移植自 ColorOS 17 `COUIGridSpringChain.smali` 的行列弹性波位移公式：
 * - 根据滚动/越界冲量（impulsePx，向下拉为正、向上推为负）与卡片所在的行列距离，
 *   计算每张海报卡片克制的微幅滞后弹性位移（上限 ±10dp）；
 * - 行距越远滞后略增，同排边缘列比中轴列有极轻微（~12%）的波面微弧，营造旗舰级跟手呼吸感。
 */
internal fun computeGridSpringWaveOffsetPx(
    impulsePx: Float,
    itemIndex: Int,
    firstVisibleIndex: Int,
    columns: Int,
    density: Float,
    maxOffsetDp: Float = 9.5f,
): Float {
    if (!impulsePx.isFinite() || abs(impulsePx) < 0.05f || columns <= 0 || density <= 0f) return 0f
    val safeCols = columns.coerceAtLeast(1)
    val itemRow = (itemIndex.coerceAtLeast(0)) / safeCols
    val firstRow = (firstVisibleIndex.coerceAtLeast(0)) / safeCols
    val relRow = (itemRow - firstRow).coerceIn(0, 7)
    val col = (itemIndex.coerceAtLeast(0)) % safeCols
    val centerCol = (safeCols - 1) * 0.5f
    val colNorm = if (centerCol > 0f) abs(col - centerCol) / centerCol else 0f

    // 向下滚动/顶部越界（impulse > 0）：下方行顺次滞后拉伸；向上推（impulse < 0）：反向渐进传递
    val rowOrder = if (impulsePx >= 0f) relRow.toFloat() else (5 - relRow).coerceAtLeast(0).toFloat()
    val rowGain = 0.22f + 0.78f * (1f - exp(-rowOrder * 0.42f))
    val colGain = 1f + 0.14f * colNorm
    val raw = impulsePx * rowGain * colGain
    val maxPx = maxOffsetDp * density
    return raw.coerceIn(-maxPx, maxPx)
}

/**
 * 零重组海报网格弹性链状态：
 * 通过独立 NestedScrollConnection 观察滑动速度与边界剩余量，仅在 graphicsLayer 阶段被海报卡片读取。
 */
@Stable
internal class GridSpringChainState(private val scope: CoroutineScope) {
    private var rawImpulsePx by mutableFloatStateOf(0f)
    val impulsePx: Float get() = rawImpulsePx

    private var enabled = true
    private var density = 1f
    private var lastEventMillis = 0L
    private var returnJob: Job? = null

    val connection = object : NestedScrollConnection {
        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            if (!enabled) return Offset.Zero
            // 越界剩余量权重更高（顶部/底部弹性波更明显），正常高速滑动保持极轻柔呼吸感
            val weighted = consumed.y * 0.11f + available.y * 0.34f
            if (abs(weighted) > 0.2f) {
                feedImpulse(weighted)
            }
            return Offset.Zero
        }
    }

    internal fun configure(isEnabled: Boolean, currentDensity: Float) {
        density = currentDensity.coerceAtLeast(1f)
        if (enabled != isEnabled) {
            enabled = isEnabled
            if (!isEnabled) {
                returnJob?.cancel()
                returnJob = null
                rawImpulsePx = 0f
            }
        }
    }

    private fun feedImpulse(deltaPx: Float) {
        val now = SystemClock.uptimeMillis()
        lastEventMillis = now
        val maxPx = 9.5f * density
        val target = (rawImpulsePx * 0.72f + deltaPx).coerceIn(-maxPx, maxPx)
        rawImpulsePx = target
        if (returnJob?.isActive == true) return
        returnJob = scope.launch {
            while (enabled) {
                val elapsed = SystemClock.uptimeMillis() - lastEventMillis
                if (elapsed >= 48L) break
                delay(48L - elapsed)
            }
            // ColorOS 17 弹簧链回弹参数：轻阻尼高刚度（damping=0.72, stiffness=320）快速无拖泥带水归零
            Animatable(rawImpulsePx).animateTo(
                targetValue = 0f,
                animationSpec = spring(dampingRatio = 0.72f, stiffness = 320f, visibilityThreshold = 0.15f),
            ) {
                rawImpulsePx = value
            }
            rawImpulsePx = 0f
        }
    }

    internal fun dispose() {
        enabled = false
        returnJob?.cancel()
        returnJob = null
        rawImpulsePx = 0f
    }
}

@Composable
internal fun rememberGridSpringChainState(enabled: Boolean): GridSpringChainState {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val reduced = LocalReducedMotion.current
    val state = remember(scope) { GridSpringChainState(scope) }
    SideEffect { state.configure(enabled && !reduced, density) }
    DisposableEffect(state) { onDispose { state.dispose() } }
    return state
}

// endregion

// region 6. ColorOS 17 Unified Expand & Collapse Physics Engine (COUI Spring + Interpolators)

/**
 * ColorOS 17 统一展开/收缩动效物理引擎：
 * 精确移植自 ColorOS 17 `COUISpringForce`、`BasePopupMenuAnimationController`、
 * `COUIBottomSheetDialog`、`IconExpandToEditParams` / `IconCollapseToNormalParams` 与四套 `COUI*EaseInterpolator`：
 *
 * 1. 弹簧参数严格遵循 COUI 原生公式：`stiffness = (2π / response)²`，`dampingRatio = 1 - bounce`；
 * 2. 展开态（Expand）：带克制有机轻弹（`bounce = 0.12..0.18`），顺势起势自然舒展；
 * 3. 收回态（Collapse）：严格临界阻尼零过冲（`bounce = 0.0` → `dampingRatio = 1.0`）且响应更快，
 *    确保所有浮层、抽屉、弹窗、图标胶囊在收回末帧精准落位，绝不越过触发锚点产生回弹错位；
 * 4. 透明度退场快于几何形变（`alphaExitResponse < geometryExitResponse`），彻底杜绝关闭后留空壳或双图标重影。
 */
internal object ColorOs17Motion {
    private const val TwoPi = 6.283185307179586

    // ColorOS 17 原生贝塞尔曲线（COUIEase / COUIMoveEase / COUIInEase / COUIOutEase）
    val Ease = CubicBezierEasing(0.33f, 0.0f, 0.67f, 1.0f)
    val MoveEase = CubicBezierEasing(0.30f, 0.0f, 0.10f, 1.0f)
    val InEase = CubicBezierEasing(0.0f, 0.0f, 0.10f, 1.0f)
    val OutEase = CubicBezierEasing(0.30f, 0.0f, 1.0f, 1.0f)

    // 1. 锚点弹出浮层（BasePopupMenuAnimationController: enter r=0.35 b=0.20, exit r=0.30 b=0.0, alphaExit r=0.25）
    const val PopupExpandResponse = 0.35f
    const val PopupExpandBounce = 0.16f
    const val PopupCollapseResponse = 0.28f
    const val PopupCollapseBounce = 0.0f
    const val PopupAlphaEnterResponse = 0.26f
    const val PopupAlphaExitResponse = 0.20f

    // 2. 搜索胶囊展开/收起（IconExpandToEditParamsHigh / IconCollapseToNormalParamsHigh）
    const val SearchExpandResponse = 0.35f
    const val SearchExpandBounce = 0.18f
    const val SearchCollapseResponse = 0.30f
    const val SearchCollapseBounce = 0.0f

    // 3. 居中弹窗 / 长按菜单 / 更新弹窗 / 独立 Dialog（COUIBottomSheetDialog center & dialog）
    const val DialogExpandResponse = 0.32f
    const val DialogExpandBounce = 0.14f
    const val DialogCollapseResponse = 0.24f
    const val DialogCollapseBounce = 0.0f
    const val DialogInitialScale = 0.88f
    const val DialogExitScale = 0.90f

    // 4. 底部抽屉 / 竖屏抽屉 / 悬浮栏（COUIBottomSheetDialog translation show/hide）
    const val SheetExpandResponse = 0.35f
    const val SheetExpandBounce = 0.0f
    const val SheetCollapseResponse = 0.26f
    const val SheetCollapseBounce = 0.0f
    const val SheetDetentResponse = 0.38f

    // 5. 内联展开折叠（筛选区 / 多源对比 / 思考链路）
    const val InlineExpandResponse = 0.34f
    const val InlineExpandBounce = 0.0f
    const val InlineCollapseResponse = 0.25f
    const val InlineCollapseBounce = 0.0f

    // 6. 海报共享元素展开与回落（HeroPosterTransition）
    const val HeroExpandResponse = 0.36f
    const val HeroExpandBounce = 0.12f
    const val HeroCollapseResponse = 0.30f
    const val HeroCollapseBounce = 0.0f

    fun stiffnessFromResponse(responseSec: Float): Float {
        val safe = responseSec.coerceAtLeast(0.05f).toDouble()
        val omega = TwoPi / safe
        return (omega * omega).toFloat()
    }

    fun dampingFromBounce(bounce: Float): Float =
        (1f - bounce).coerceIn(0.05f, 1.5f)

    fun floatSpringSpec(response: Float, bounce: Float): FloatSpringSpec =
        FloatSpringSpec(
            dampingRatio = dampingFromBounce(bounce),
            stiffness = stiffnessFromResponse(response),
        )

    fun <T> springSpec(
        response: Float,
        bounce: Float,
        visibilityThreshold: T? = null,
    ): SpringSpec<T> = spring(
        dampingRatio = dampingFromBounce(bounce),
        stiffness = stiffnessFromResponse(response),
        visibilityThreshold = visibilityThreshold,
    )

    fun floatExpand(reduced: Boolean, response: Float = PopupExpandResponse, bounce: Float = PopupExpandBounce) =
        if (reduced) snap<Float>() else springSpec<Float>(response, bounce)

    fun floatCollapse(reduced: Boolean, response: Float = PopupCollapseResponse) =
        if (reduced) snap<Float>() else springSpec<Float>(response, 0f)

    fun offsetExpand(reduced: Boolean, response: Float = SheetExpandResponse, bounce: Float = SheetExpandBounce) =
        if (reduced) snap<IntOffset>() else springSpec<IntOffset>(response, bounce)

    fun offsetCollapse(reduced: Boolean, response: Float = SheetCollapseResponse) =
        if (reduced) snap<IntOffset>() else springSpec<IntOffset>(response, 0f)

    fun sizeExpand(reduced: Boolean, response: Float = InlineExpandResponse) =
        if (reduced) snap<IntSize>() else springSpec<IntSize>(response, InlineExpandBounce)

    fun sizeCollapse(reduced: Boolean, response: Float = InlineCollapseResponse) =
        if (reduced) snap<IntSize>() else springSpec<IntSize>(response, InlineCollapseBounce)

    /** 遮罩淡入淡出：淡出略快于主体缩放收拢，避免关闭后短暂发暗。 */
    fun scrimEnter(reduced: Boolean): EnterTransition =
        fadeIn(floatExpand(reduced, response = PopupAlphaEnterResponse, bounce = 0f))

    fun scrimExit(reduced: Boolean): ExitTransition =
        fadeOut(floatCollapse(reduced, response = PopupAlphaExitResponse))

    /** 居中卡片 / 弹窗主体展开与收回（展开轻弹，收回零过冲紧致收敛）。 */
    fun dialogCardEnter(
        reduced: Boolean,
        initialScale: Float = DialogInitialScale,
        transformOrigin: TransformOrigin = TransformOrigin.Center,
    ): EnterTransition =
        fadeIn(floatExpand(reduced, response = PopupAlphaEnterResponse, bounce = 0f)) +
            scaleIn(
                initialScale = initialScale,
                transformOrigin = transformOrigin,
                animationSpec = floatExpand(reduced, response = DialogExpandResponse, bounce = DialogExpandBounce),
            )

    fun dialogCardExit(
        reduced: Boolean,
        targetScale: Float = DialogExitScale,
        transformOrigin: TransformOrigin = TransformOrigin.Center,
    ): ExitTransition =
        fadeOut(floatCollapse(reduced, response = PopupAlphaExitResponse)) +
            scaleOut(
                targetScale = targetScale,
                transformOrigin = transformOrigin,
                animationSpec = floatCollapse(reduced, response = DialogCollapseResponse),
            )

    /** 锚点悬浮气泡 / 右侧抽屉 / 控速条展开与收回。 */
    fun popupEnter(
        reduced: Boolean,
        initialScale: Float = 0.90f,
        transformOrigin: TransformOrigin = TransformOrigin.Center,
        slideOffsetY: ((fullHeight: Int) -> Int)? = null,
    ): EnterTransition {
        var transition = fadeIn(floatExpand(reduced, response = PopupAlphaEnterResponse, bounce = 0f)) +
            scaleIn(
                initialScale = initialScale,
                transformOrigin = transformOrigin,
                animationSpec = floatExpand(reduced, response = PopupExpandResponse, bounce = PopupExpandBounce),
            )
        if (slideOffsetY != null) {
            transition += slideInVertically(
                animationSpec = offsetExpand(reduced, response = PopupExpandResponse, bounce = 0f),
                initialOffsetY = slideOffsetY,
            )
        }
        return transition
    }

    fun popupExit(
        reduced: Boolean,
        targetScale: Float = 0.92f,
        transformOrigin: TransformOrigin = TransformOrigin.Center,
        slideOffsetY: ((fullHeight: Int) -> Int)? = null,
    ): ExitTransition {
        var transition = fadeOut(floatCollapse(reduced, response = PopupAlphaExitResponse)) +
            scaleOut(
                targetScale = targetScale,
                transformOrigin = transformOrigin,
                animationSpec = floatCollapse(reduced, response = PopupCollapseResponse),
            )
        if (slideOffsetY != null) {
            transition += slideOutVertically(
                animationSpec = offsetCollapse(reduced, response = PopupCollapseResponse),
                targetOffsetY = slideOffsetY,
            )
        }
        return transition
    }

    /** 顶部/底部滑出抽屉与悬浮栏（严格临界阻尼，杜绝边缘漏缝与过冲抖动）。 */
    fun verticalBarEnter(
        reduced: Boolean,
        fromTop: Boolean = false,
        fractionDivisor: Int = 2,
        withScale: Boolean = false,
    ): EnterTransition {
        val sign = if (fromTop) -1 else 1
        var transition = fadeIn(floatExpand(reduced, response = PopupAlphaEnterResponse, bounce = 0f)) +
            slideInVertically(offsetExpand(reduced, response = SheetExpandResponse, bounce = 0f)) {
                sign * (it / fractionDivisor.coerceAtLeast(1))
            }
        if (withScale) {
            transition += scaleIn(
                initialScale = 0.94f,
                transformOrigin = TransformOrigin(0.5f, if (fromTop) 0f else 1f),
                animationSpec = floatExpand(reduced, response = SheetExpandResponse, bounce = 0.08f),
            )
        }
        return transition
    }

    fun verticalBarExit(
        reduced: Boolean,
        toTop: Boolean = false,
        fractionDivisor: Int = 2,
        withScale: Boolean = false,
    ): ExitTransition {
        val sign = if (toTop) -1 else 1
        var transition = fadeOut(floatCollapse(reduced, response = PopupAlphaExitResponse)) +
            slideOutVertically(offsetCollapse(reduced, response = SheetCollapseResponse)) {
                sign * (it / fractionDivisor.coerceAtLeast(1))
            }
        if (withScale) {
            transition += scaleOut(
                targetScale = 0.95f,
                transformOrigin = TransformOrigin(0.5f, if (toTop) 0f else 1f),
                animationSpec = floatCollapse(reduced, response = SheetCollapseResponse),
            )
        }
        return transition
    }

    /** 侧边滑出浮钮（全屏锁屏、抓拍、跳过片头）。 */
    fun horizontalEdgeEnter(reduced: Boolean, fromEnd: Boolean): EnterTransition {
        val sign = if (fromEnd) 1 else -1
        return fadeIn(floatExpand(reduced, response = PopupAlphaEnterResponse, bounce = 0f)) +
            slideInHorizontally(offsetExpand(reduced, response = SheetExpandResponse, bounce = 0f)) { sign * (it / 3) } +
            scaleIn(
                initialScale = 0.92f,
                transformOrigin = TransformOrigin(if (fromEnd) 1f else 0f, 0.5f),
                animationSpec = floatExpand(reduced, response = PopupExpandResponse, bounce = 0.10f),
            )
    }

    fun horizontalEdgeExit(reduced: Boolean, toEnd: Boolean): ExitTransition {
        val sign = if (toEnd) 1 else -1
        return fadeOut(floatCollapse(reduced, response = PopupAlphaExitResponse)) +
            slideOutHorizontally(offsetCollapse(reduced, response = SheetCollapseResponse)) { sign * (it / 3) } +
            scaleOut(
                targetScale = 0.94f,
                transformOrigin = TransformOrigin(if (toEnd) 1f else 0f, 0.5f),
                animationSpec = floatCollapse(reduced, response = PopupCollapseResponse),
            )
    }

    /** 列表内联展开与收缩（筛选面板、已选条件条、多源对比、思考链路）。 */
    fun inlineExpandEnter(reduced: Boolean, expandFrom: Alignment.Vertical = Alignment.Top): EnterTransition =
        fadeIn(floatExpand(reduced, response = PopupAlphaEnterResponse, bounce = 0f)) +
            expandVertically(
                animationSpec = sizeExpand(reduced, response = InlineExpandResponse),
                expandFrom = expandFrom,
            )

    fun inlineCollapseExit(reduced: Boolean, shrinkTowards: Alignment.Vertical = Alignment.Top): ExitTransition =
        fadeOut(floatCollapse(reduced, response = PopupAlphaExitResponse)) +
            shrinkVertically(
                animationSpec = sizeCollapse(reduced, response = InlineCollapseResponse),
                shrinkTowards = shrinkTowards,
            )

    /** 全页级覆层展开与收回（影片详情页、非共享元素回退播放舞台）。 */
    fun pageOverlayEnter(reduced: Boolean): EnterTransition =
        fadeIn(floatExpand(reduced, response = PopupAlphaEnterResponse, bounce = 0f)) +
            slideInVertically(offsetExpand(reduced, response = SheetExpandResponse, bounce = 0f)) { (it * 0.06f).toInt() } +
            scaleIn(
                initialScale = 0.97f,
                animationSpec = floatExpand(reduced, response = SheetExpandResponse, bounce = 0f),
            )

    fun pageOverlayExit(reduced: Boolean): ExitTransition =
        fadeOut(floatCollapse(reduced, response = PopupAlphaExitResponse)) +
            slideOutVertically(offsetCollapse(reduced, response = SheetCollapseResponse)) { (it * 0.06f).toInt() } +
            scaleOut(
                targetScale = 0.97f,
                animationSpec = floatCollapse(reduced, response = SheetCollapseResponse),
            )
}

/**
 * 独立 `Dialog(...)` 窗口专用的 ColorOS 17 展开/收回容器：
 * 首次挂载时以 ColorOS 17 居中弹窗轻弹弹簧（scale 0.88 → 1.0, bounce=0.14）绽放；
 * 触发 `animateDismiss()` 时以零过冲临界阻尼（scale → 0.90, bounce=0.0）收口后再真正销毁窗口。
 */
@Composable
internal fun ColorOs17DialogSurface(
    onDismissFinished: () -> Unit,
    modifier: Modifier = Modifier,
    transformOrigin: TransformOrigin = TransformOrigin.Center,
    content: @Composable BoxScope.(animateDismiss: () -> Unit) -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val scope = rememberCoroutineScope()
    val latestOnDismiss by rememberUpdatedState(onDismissFinished)
    val scale = remember { Animatable(if (reduced) 1f else ColorOs17Motion.DialogInitialScale) }
    val alpha = remember { Animatable(if (reduced) 1f else 0f) }
    var dismissing by remember { mutableStateOf(false) }

    LaunchedEffect(reduced) {
        if (reduced) {
            scale.snapTo(1f)
            alpha.snapTo(1f)
        } else {
            launch {
                alpha.animateTo(
                    1f,
                    ColorOs17Motion.springSpec(ColorOs17Motion.PopupAlphaEnterResponse, 0f),
                )
            }
            scale.animateTo(
                1f,
                ColorOs17Motion.springSpec(ColorOs17Motion.DialogExpandResponse, ColorOs17Motion.DialogExpandBounce),
            )
        }
    }

    val animateDismiss: () -> Unit = remember(reduced, scope) {
        {
            if (!dismissing) {
                dismissing = true
                if (reduced) {
                    latestOnDismiss()
                } else {
                    scope.launch {
                        val fadeJob = launch {
                            alpha.animateTo(
                                0f,
                                ColorOs17Motion.springSpec(ColorOs17Motion.PopupAlphaExitResponse, 0f),
                            )
                        }
                        scale.animateTo(
                            ColorOs17Motion.DialogExitScale,
                            ColorOs17Motion.springSpec(ColorOs17Motion.DialogCollapseResponse, 0f),
                        )
                        fadeJob.join()
                        latestOnDismiss()
                    }
                }
            }
        }
    }

    Box(
        modifier = modifier.graphicsLayer {
            this.transformOrigin = transformOrigin
            scaleX = scale.value
            scaleY = scale.value
            this.alpha = alpha.value.coerceIn(0f, 1f)
        },
        contentAlignment = Alignment.Center,
    ) {
        content(animateDismiss)
    }
}

/**
 * 封装系统 `Dialog` 的 ColorOS 17 统一展开/收回弹窗宿主：
 * 拦截返回键与空白处点击，先完成 ColorOS 17 零过冲弹簧收缩后再关闭窗口，消除生硬闪现/闪退。
 */
@Composable
internal fun ColorOs17Dialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    transformOrigin: TransformOrigin = TransformOrigin.Center,
    onInterceptDismiss: ((animateDismiss: () -> Unit) -> Unit)? = null,
    content: @Composable BoxScope.(animateDismiss: () -> Unit) -> Unit,
) {
    var dismissTrigger by remember { mutableStateOf<(() -> Unit)?>(null) }
    val latestIntercept by rememberUpdatedState(onInterceptDismiss)
    val latestFinish by rememberUpdatedState(onDismissRequest)
    Dialog(
        onDismissRequest = {
            val trigger = dismissTrigger ?: latestFinish
            val intercept = latestIntercept
            if (intercept != null) intercept(trigger) else trigger()
        },
        properties = properties,
    ) {
        ColorOs17DialogSurface(
            onDismissFinished = { latestFinish() },
            transformOrigin = transformOrigin,
        ) { animateDismiss ->
            SideEffect { dismissTrigger = animateDismiss }
            content(animateDismiss)
        }
    }
}

// endregion
