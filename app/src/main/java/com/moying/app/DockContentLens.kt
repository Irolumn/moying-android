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
): Modifier {
    if (!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return this
    val lens = remember { runCatching { DockContentLens() }.getOrNull() } ?: return this
    return graphicsLayer {
        val lift = amount().coerceIn(0f, 1f)
        renderEffect = if (lift <= .002f || size.isEmpty()) null else lens.effect(bounds(size), lift)
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class DockContentLens {
    private val shader = RuntimeShader(DOCK_CONTENT_SHADER)

    fun effect(bounds: Rect, lift: Float): androidx.compose.ui.graphics.RenderEffect {
        shader.setFloatUniform("rect", bounds.left, bounds.top, bounds.right, bounds.bottom)
        shader.setFloatUniform("lift", lift)
        return snapshotNavigationGlassFilter(shader, null).asComposeRenderEffect()
    }
}

// Vary refraction only within the moving capsule. The outer edge maps to itself for a seamless crossing.
private const val DOCK_CONTENT_SHADER = """
uniform shader content;
uniform float4 rect;
uniform float lift;

half4 main(float2 p) {
    float2 extent = max((rect.zw - rect.xy) * 0.5, float2(1.0));
    float2 q = p - (rect.xy + rect.zw) * 0.5;
    float radius = min(extent.x, extent.y);
    float2 axis = extent - radius;
    float2 delta = q - clamp(q, -axis, axis);
    float depth = 1.0 - length(delta) / radius;
    if (depth <= 0.0) return content.eval(p);
    float edge = smoothstep(0.0, 0.44, depth);
    float ring = 4.0 * edge * (1.0 - edge);
    float magnify = 0.105 * lift * edge;
    float2 bend = delta * (0.045 * lift * ring);
    return content.eval(p - q * magnify + bend);
}
"""
