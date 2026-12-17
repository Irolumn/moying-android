package com.moying.app

import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign

/** A reversible transition. Time is animation time, so the system duration scale is respected. */
internal data class CapsuleFrame(
    val growth: Float = 0f,
    val velocity: Float = 0f,
    val roundness: Float = 1f,
    val dip: Float = 0f,
    val lift: Float = 0f,
    val join: Float = 0f,
    val content: Float = 0f,
    val glyph: Float = 1f,
    val neighbors: Float = 1f,
    val slot: Float = 0f,
    val cancel: Float = 0f,
    val swell: Float = 0f,
    val fieldLift: Float = 0f,
) {
    companion object {
        val Closed = CapsuleFrame()
        val Open = CapsuleFrame(growth = 1f, roundness = 0f, content = 1f, glyph = 0f,
            neighbors = 0f, slot = 1f, cancel = 1f)
    }
}

private fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t

private fun ramp(ms: Float, start: Int, end: Int): Float {
    val t = ((ms - start) / (end - start)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

private fun pulse(ms: Float, start: Int, peak: Int, end: Int) =
    ramp(ms, start, peak) * (1f - ramp(ms, peak, end))

internal class CapsuleTransition(
    private val from: CapsuleFrame,
    private val opening: Boolean,
    private val search: Boolean,
) {
    val duration = when {
        search && opening -> 360
        search -> 340
        opening -> 380
        else -> 340
    }
    private val target = if (opening) CapsuleFrame.Open else CapsuleFrame.Closed
    private val distance = abs(target.growth - from.growth).coerceAtMost(1f)
    private val travel = when {
        search && opening -> FloatSpringSpec(.82f, 440f)
        search -> FloatSpringSpec(.84f, 480f)
        opening -> FloatSpringSpec(.80f, 430f)
        else -> FloatSpringSpec(.86f, 460f)
    }
    // Limit momentum inherited by the return so a quick reversal cannot fling a panel offscreen.
    private val initialSpeed = if (search) from.velocity.coerceIn(-6f, 6f) else from.velocity.coerceIn(-4f, 4f)

    fun at(ms: Float): CapsuleFrame {
        if (ms <= 0f) return from
        if (ms >= duration) return target
        val nanos = (ms.coerceAtLeast(0f) * 1_000_000f).toLong()
        val tail = ramp(ms, duration - 75, duration)
        val raw = travel.getValueFromNanos(nanos, from.growth, target.growth, initialSpeed)
        val growth = mix(raw, target.growth, tail).coerceIn(-.03f, 1.03f)
        val velocity = travel.getVelocityFromNanos(nanos, from.growth, target.growth, initialSpeed) * (1f - tail)
        val clampedGrowth = growth.coerceIn(0f, 1f)
        val fade = 1f - ramp(ms, 0, 90)
        if (search) {
            val lift = if (opening) pulse(ms, 15, 115, 250) else pulse(ms, 30, 110, 220)
            return CapsuleFrame(
                growth = growth, velocity = velocity,
                content = mix(from.content, target.content, if (opening) ramp(ms, 55, 200) else ramp(ms, 0, 130)),
                glyph = mix(from.glyph, target.glyph, if (opening) ramp(ms, 0, 60) else ramp(ms, 165, 295)),
                neighbors = mix(from.neighbors, target.neighbors, if (opening) ramp(ms, 0, 95) else ramp(ms, 115, 255)),
                slot = mix(from.slot, target.slot, if (opening) ramp(ms, 0, 95) else ramp(ms, 100, 240)),
                cancel = mix(from.cancel, target.cancel, if (opening) ramp(ms, 65, 195) else ramp(ms, 15, 145)),
                swell = from.swell * fade + if (opening) 0f else distance * pulse(ms, 175, 245, 340) * 0.5f,
                fieldLift = (from.fieldLift * fade + lift * distance).coerceIn(0f, 1f),
            )
        }
        // 单体连续玻璃展开/收起：内容随玻璃尺寸同步缩放淡入淡出，关闭时不出现长时间空白壳，角标在收口瞬间无缝回归。
        val roundness = (1f - clampedGrowth).coerceIn(0f, 1f)
        val contentAlpha = if (opening) {
            mix(from.content, 1f, smoothstep(0.14f, 0.84f, clampedGrowth))
        } else {
            min(from.content, smoothstep(0.22f, 0.90f, clampedGrowth))
        }
        val glyphAlpha = if (opening) {
            from.glyph * (1f - ramp(ms, 0, 72))
        } else {
            max(from.glyph, 1f - smoothstep(0.06f, 0.40f, clampedGrowth))
        }
        return CapsuleFrame(
            growth = growth,
            velocity = velocity,
            roundness = roundness,
            dip = 0f,
            lift = 0f,
            join = 0f,
            content = contentAlpha.coerceIn(0f, 1f),
            glyph = glyphAlpha.coerceIn(0f, 1f),
        )
    }
}

internal data class DropBounds(val surface: Rect, val drop: Rect, val radius: Float) {
    /** Fit the content's rounded corners inside the moving outline cleanly across all aspect ratios. */
    fun contentScale(width: Float, height: Float, corner: Float): Float {
        val inset = 2f - kotlin.math.sqrt(2f)
        val cut = inset * radius
        val finalCut = inset * min(corner, min(width, height) * .5f)
        val safeW = (width - finalCut).coerceAtLeast(1f)
        val safeH = (height - finalCut).coerceAtLeast(1f)
        val cornerLimit = min((surface.width - cut) / safeW, (surface.height - cut) / safeH)
        val edgeLimit = min(surface.width / width.coerceAtLeast(1f), surface.height / height.coerceAtLeast(1f))
        return min(cornerLimit, edgeLimit).coerceAtLeast(.001f)
    }
}

private fun centered(center: Offset, w: Float, h: Float) =
    Rect(center.x - w / 2f, center.y - h / 2f, center.x + w / 2f, center.y + h / 2f)

/** 单体平滑形变：玻璃表面从触发按钮的精确像素胶囊连续展开为目标面板并原路收回，彻底消除分离孤点与葫芦凸起。 */
internal fun CapsuleFrame.popupBounds(
    anchor: Rect, target: Rect, corner: Float, density: Float,
): DropBounds {
    val axis = target.center - anchor.center
    val width = mix(anchor.width, target.width, growth).coerceAtLeast(1f)
    val height = mix(anchor.height, target.height, growth).coerceAtLeast(1f)
    val center = anchor.center + axis * growth
    val startRadius = min(anchor.width, anchor.height) * .5f
    val endRadius = min(corner, min(target.width, target.height) * .5f)
    val maxCurrentRadius = min(width, height) * .5f
    val radius = mix(endRadius, startRadius, roundness).coerceIn(0f, maxCurrentRadius)
    val surface = centered(center, width, height)
    return DropBounds(surface = surface, drop = surface, radius = radius)
}

internal fun CapsuleFrame.searchBounds(anchor: Rect, field: Rect, density: Float): Rect {
    val extra = (fieldLift * 1.4f + swell * 2.2f) * density
    val w = mix(anchor.width, field.width, growth).coerceAtLeast(1f)
    val h = mix(anchor.height, field.height, growth).coerceAtLeast(1f)
    return centered(anchor.center + (field.center - anchor.center) * growth, w, h).inflate(extra)
}
