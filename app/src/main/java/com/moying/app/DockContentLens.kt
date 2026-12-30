package com.moying.app

import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density

/** The foreground is sampled once. Its real controls and accessibility nodes stay in their original layout. */
@Composable
internal fun Modifier.dockContentLens(
    enabled: Boolean,
    amount: () -> Float,
    bounds: Density.(Size) -> Rect,
    cornerRadius: (Density.(Size, Rect) -> Float)? = null,
): Modifier {
    if (!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return this
    val lens = remember { runCatching { DockContentLens() }.getOrNull() } ?: return this
    return graphicsLayer {
        val lift = amount().coerceIn(0f, 1f)
        renderEffect = if (lift <= .002f || size.isEmpty()) null else {
            val rect = bounds(size)
            lens.effect(rect, lift, cornerRadius?.invoke(this, size, rect))
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class DockContentLens {
    private val shader = RuntimeShader(DOCK_CONTENT_SHADER)

    fun effect(bounds: Rect, lift: Float, cornerRadius: Float? = null): androidx.compose.ui.graphics.RenderEffect {
        shader.setFloatUniform("rect", bounds.left, bounds.top, bounds.right, bounds.bottom)
        shader.setFloatUniform("lift", lift)
        shader.setFloatUniform("cornerRadius", resolveShaderCapsuleCornerRadius(bounds, cornerRadius))
        return snapshotNavigationGlassFilter(shader, null).asComposeRenderEffect()
    }
}

// Vary refraction only within the moving lens (pill or rounded square). The outer edge maps to itself cleanly.
private const val DOCK_CONTENT_SHADER = """
uniform shader content;
uniform float4 rect;
uniform float lift;
uniform float cornerRadius;

half4 main(float2 p) {
    float2 extent = max((rect.zw - rect.xy) * 0.5, float2(1.0));
    float2 q = p - (rect.xy + rect.zw) * 0.5;
    float minExtent = min(extent.x, extent.y);
    float r = clamp(cornerRadius, 0.0, minExtent);
    float2 inner = extent - float2(r);
    float2 a = abs(q) - inner;
    float sd = min(max(a.x, a.y), 0.0) + length(max(a, 0.0)) - r;
    if (sd >= 0.0) return content.eval(p);
    float depth = clamp(-sd / max(minExtent, 1.0), 0.0, 1.0);
    float edge = smoothstep(0.0, 0.44, depth);
    float ring = 4.0 * edge * (1.0 - edge);
    float magnify = 0.105 * lift * edge;
    float2 sgn = mix(float2(-1.0), float2(1.0), step(float2(0.0), q));
    float2 outPos = max(a, float2(0.0));
    float2 normal = (outPos.x + outPos.y > 0.0001)
        ? (sgn * normalize(outPos))
        : (a.x > a.y ? float2(sgn.x, 0.0) : float2(0.0, sgn.y));
    float2 bend = normal * ((1.0 - depth) * minExtent * 0.045 * lift * ring);
    return content.eval(p - q * magnify + bend);
}
"""
