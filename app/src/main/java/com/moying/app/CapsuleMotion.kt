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

private fun pulse(ms: Float, start: Int, peak: Int, end: Int) =
    ramp(ms, start, peak) * (1f - ramp(ms, peak, end))

internal class CapsuleTransition(
    private val from: CapsuleFrame,
    private val opening: Boolean,
    private val search: Boolean,
) {
    val duration = when {
        opening -> 450
        search -> 550
        else -> 500
    }
    private val target = if (opening) CapsuleFrame.Open else CapsuleFrame.Closed
    private val distance = abs(target.growth - from.growth).coerceAtMost(1f)
    private val delay = when {
        !search || (from != CapsuleFrame.Closed && from != CapsuleFrame.Open) -> 0
        opening -> 50
        else -> 40
    }
    private val travel = when {
        search && opening -> FloatSpringSpec(.75f, 390f)
        search -> FloatSpringSpec(.75f, 600f)
        opening -> FloatSpringSpec(.754f, 400f)
        else -> FloatSpringSpec(.80f, 165f)
    }
    private val cornerSpring = FloatSpringSpec(.75f, 324f)
    // Limit momentum inherited by the slower return so a quick reversal cannot fling a full panel offscreen.
    private val initialSpeed = if (search) from.velocity else from.velocity.coerceIn(-4f, 4f)

    fun at(ms: Float): CapsuleFrame {
        if (ms <= 0f) return from
        if (ms >= duration) return target
        val nanos = ((ms - delay).coerceAtLeast(0f) * 1_000_000).toLong()
        val tail = ramp(ms, duration - 95, duration)
        val raw = travel.getValueFromNanos(nanos, from.growth, target.growth, initialSpeed)
        val growth = mix(raw, target.growth, tail).coerceIn(-.04f, 1.04f)
        val velocity = travel.getVelocityFromNanos(nanos, from.growth, target.growth, initialSpeed) * (1f - tail)
        val fade = 1f - ramp(ms, 0, 100)
        if (search) {
            val lift = if (opening) pulse(ms, 20, 125, 290) else pulse(ms, 60, 163, 320)
            return CapsuleFrame(
                growth = growth, velocity = velocity,
                content = mix(from.content, target.content, if (opening) ramp(ms, 70, 220) else ramp(ms, 0, 40)),
                glyph = mix(from.glyph, target.glyph, if (opening) ramp(ms, 0, 30) else ramp(ms, 285, 455)),
                neighbors = mix(from.neighbors, target.neighbors, if (opening) ramp(ms, 15, 80) else ramp(ms, 155, 255)),
                slot = mix(from.slot, target.slot, if (opening) ramp(ms, 0, 80) else ramp(ms, 170, 330)),
                cancel = mix(from.cancel, target.cancel, if (opening) ramp(ms, 80, 200) else ramp(ms, 100, 195)),
                swell = from.swell * fade + if (opening) 0f else distance * pulse(ms, 265, 360, 550),
                fieldLift = (from.fieldLift * fade + lift * distance).coerceIn(0f, 1f),
            )
        }
        val corners = if (opening) {
            val elapsed = ((ms - 70f).coerceAtLeast(0f) * 1_000_000).toLong()
            cornerSpring.getValueFromNanos(elapsed, from.roundness, 0f, 0f) * (1f - tail)
        } else mix(from.roundness, 1f, ramp(ms, 0, 285))
        val join = if (opening) pulse(ms, 0, 56, 205) else pulse(ms, 0, 72, 440)
        return CapsuleFrame(
            growth = growth, velocity = velocity, roundness = corners.coerceIn(0f, 1f),
            dip = from.dip * fade + distance * if (opening) 2f * pulse(ms, 0, 97, 275) else pulse(ms, 0, 72, 195),
            lift = from.lift * fade + if (opening) 0f else distance * pulse(ms, 0, 176, 374),
            join = (from.join * fade + join * distance).coerceAtMost(1f),
            content = if (opening) mix(from.content, 1f, growth.coerceIn(0f, 1f)) else from.content * fade * fade,
            glyph = if (opening) from.glyph * (1f - ramp(ms, 0, 48)) else mix(from.glyph, 1f, ramp(ms, 0, 405)),
        )
    }
}

internal data class DropBounds(val surface: Rect, val drop: Rect, val radius: Float) {
    /** Fit the content's rounded corners inside the moving outline, including its circular phase. */
    fun contentScale(width: Float, height: Float, corner: Float): Float {
        // Combined inset of both 45° tangents of a rounded rectangle, in units of radius.
        val inset = 2f - kotlin.math.sqrt(2f)
        val cut = inset * radius
        val finalCut = inset * min(corner, min(width, height) * .5f)
        val cornerLimit = min((surface.width - cut) / (width - finalCut), (surface.height - cut) / (height - finalCut))
        // During spring overshoot the rounded content can clear the corners but cross a flat edge.
        val edgeLimit = min(surface.width / width, surface.height / height)
        return min(cornerLimit, edgeLimit).coerceAtLeast(.001f)
    }
}

private fun centered(center: Offset, w: Float, h: Float) =
    Rect(center.x - w / 2f, center.y - h / 2f, center.x + w / 2f, center.y + h / 2f)

/** The small drop and the growing surface move independently, sharing a single optical outline. */
internal fun CapsuleFrame.popupBounds(
    anchor: Rect, target: Rect, corner: Float, density: Float,
): DropBounds {
    val t = growth.coerceIn(0f, 1f)
    val axis = target.center - anchor.center
    val travel = abs(axis.y)
    val short = min(anchor.width, anchor.height)
    val seed = .42f * short
    val span = mix(seed, target.width, growth).coerceAtLeast(1f)
    val width = span + (anchor.width - short) * (1f - t)
    val height = (span * mix(1f, target.height / target.width, t) + (anchor.height - short) * (1f - t))
        .coerceAtLeast(1f)
    val dipLimit = min(22f * density, travel * .12f)
    val center = anchor.center + axis * growth + Offset(0f, sign(axis.y) * dipLimit * dip)
    val rounding = min(width, height) * .5f
    val radius = mix(min(corner, rounding), rounding, roundness)
    val dropScale = 1f - .75f * t
    val inset = max(anchor.width, anchor.height) * .125f + 32f * density
    val inner = target.deflate(inset)
    val sink = if (inner.isEmpty) target.center else Offset(
        (anchor.center.x + axis.x * .25f).coerceIn(inner.left, inner.right),
        (anchor.center.y + axis.y * .25f).coerceIn(inner.top, inner.bottom),
    )
    val rebound = sign(axis.y) * min(19f * density, travel * .25f) * lift
    val dropCenter = anchor.center + (sink - anchor.center) * growth - Offset(0f, rebound)
    return DropBounds(centered(center, width, height),
        centered(dropCenter, anchor.width * dropScale, anchor.height * dropScale), radius)
}

internal fun CapsuleFrame.searchBounds(anchor: Rect, field: Rect, density: Float): Rect {
    val extra = (fieldLift * 1.8f + swell * 2.8f) * density
    val w = mix(anchor.width, field.width, growth).coerceAtLeast(1f)
    val h = mix(anchor.height, field.height, growth).coerceAtLeast(1f)
    return centered(anchor.center + (field.center - anchor.center) * growth, w, h).inflate(extra)
}
