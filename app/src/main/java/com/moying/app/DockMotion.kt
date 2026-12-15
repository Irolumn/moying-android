package com.moying.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sign
import kotlin.math.tanh
import kotlinx.coroutines.flow.drop

/** Position in tabs. Sample the visible lens, including spring travel after the pointer has left. */
internal class DockStrain(private var last: Float) {
    private var speed = 0f
    private var rate = 0f
    var value = 0f
        private set

    fun step(position: Float, seconds: Float): Boolean {
        val dt = seconds.coerceIn(1f / 240f, 1f / 30f)
        val sample = ((position - last) / dt).coerceIn(-12f, 12f)
        last = position
        val before = speed
        speed += (sample - speed) * (1f - exp(-dt * 35f))
        val braking = ((before - speed) * sign(before) / dt).coerceAtLeast(0f)
        val target = .144f * tanh(abs(speed) * .24f) - .12f * tanh(braking * .03f)
        // Substeps keep the damping similar on 60/90/120 Hz screens and after a late frame.
        val count = kotlin.math.ceil(dt * 120f).toInt()
        val substep = dt / count
        repeat(count) {
            rate += ((target - value) * 520f - rate * 27f) * substep
            value = (value + rate * substep).coerceIn(-.10f, .16f)
        }
        if (abs(speed) > .015f || abs(value) > .0008f || abs(rate) > .02f) return true
        speed = 0f
        rate = 0f
        value = 0f
        return false
    }
}

@Composable
internal fun rememberDockStrain(position: State<Float>, enabled: Boolean): State<Float> {
    val strain = remember(enabled) { mutableFloatStateOf(0f) }
    LaunchedEffect(position, enabled) {
        if (!enabled) return@LaunchedEffect
        val spring = DockStrain(position.value)
        // No ticker at rest, and no subscription to wallpaper or scrolling-list invalidations.
        snapshotFlow { position.value }.drop(1).collect {
            var lastFrame = 0L
            do {
                val moving = withFrameNanos { now ->
                    val dt = if (lastFrame == 0L) 1f / 60f else (now - lastFrame) * 1e-9f
                    lastFrame = now
                    spring.step(position.value, dt)
                }
                strain.floatValue = spring.value
            } while (moving)
        }
    }
    return strain
}
